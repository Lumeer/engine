/*
 * Lumeer: Modern Data Definition and Processing Platform
 *
 * Copyright (C) since 2017 Lumeer.io, s.r.o. and/or its affiliates.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package io.lumeer.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class Auth0KeyProviderTest {

   private static final String ISSUER = "https://lumeer.test/";

   private static KeyPair first;
   private static KeyPair second;

   private final Map<String, RSAPublicKey> published = new HashMap<>();
   private final AtomicInteger loads = new AtomicInteger();
   private final AtomicLong time = new AtomicLong(1_000_000);
   private boolean failing;
   private Auth0KeyProvider provider;
   private JWTVerifier verifier;

   @BeforeAll
   public static void createKeys() throws Exception {
      final KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      first = generator.generateKeyPair();
      second = generator.generateKeyPair();
   }

   @BeforeEach
   public void setUp() {
      published.put("first", (RSAPublicKey) first.getPublic());
      provider = new Auth0KeyProvider(() -> {
         loads.incrementAndGet();
         if (failing) {
            throw new IllegalStateException("no answer");
         }
         return new HashMap<>(published);
      }, time::get);
      verifier = JWT.require(Algorithm.RSA256(provider)).withIssuer(ISSUER).build();
   }

   @Test
   public void tokenIsCheckedWithTheKeyItNames() {
      published.put("second", (RSAPublicKey) second.getPublic());

      verifier.verify(token(first, "first", ISSUER));
      verifier.verify(token(second, "second", ISSUER));

      assertThat(loads.get()).isEqualTo(1);
   }

   @Test
   public void tokenSignedWithAnotherKeyThanItNamesIsRefused() {
      published.put("second", (RSAPublicKey) second.getPublic());

      assertThatThrownBy(() -> verifier.verify(token(second, "first", ISSUER))).isInstanceOf(JWTVerificationException.class);
   }

   @Test
   public void tokenWithoutKeyIdIsRefused() {
      assertThatThrownBy(() -> verifier.verify(token(first, null, ISSUER))).isInstanceOf(JWTVerificationException.class);
      assertThat(loads.get()).isZero();
   }

   @Test
   public void tokenOfAnotherIssuerIsRefused() {
      assertThatThrownBy(() -> verifier.verify(token(first, "first", "https://somebody-else.test/"))).isInstanceOf(JWTVerificationException.class);
   }

   @Test
   public void newKeyIsFoundAfterRotationWithoutRestart() {
      verifier.verify(token(first, "first", ISSUER));

      published.put("second", (RSAPublicKey) second.getPublic());
      time.addAndGet(Auth0KeyProvider.RELOAD_PERIOD_MILLIS);
      verifier.verify(token(second, "second", ISSUER));

      assertThat(loads.get()).isEqualTo(2);
   }

   @Test
   public void unknownKeyIdsDoNotMakeTheKeysReadAgainAndAgain() {
      verifier.verify(token(first, "first", ISSUER));

      for (int i = 0; i < 50; i++) {
         final String keyId = "unknown-" + i;
         assertThatThrownBy(() -> verifier.verify(token(second, keyId, ISSUER))).isInstanceOf(JWTVerificationException.class);
      }
      assertThat(loads.get()).isEqualTo(1);

      time.addAndGet(Auth0KeyProvider.RELOAD_PERIOD_MILLIS);
      assertThatThrownBy(() -> verifier.verify(token(second, "unknown", ISSUER))).isInstanceOf(JWTVerificationException.class);
      assertThat(loads.get()).isEqualTo(2);
   }

   @Test
   public void failedReadingKeepsTheKnownKeysAndIsTriedAgainLater() {
      failing = true;
      assertThatThrownBy(() -> verifier.verify(token(first, "first", ISSUER))).isInstanceOf(JWTVerificationException.class);

      // the identity provider answers again, but it is asked only after a while
      failing = false;
      assertThatThrownBy(() -> verifier.verify(token(first, "first", ISSUER))).isInstanceOf(JWTVerificationException.class);
      time.addAndGet(Auth0KeyProvider.RELOAD_PERIOD_MILLIS);
      verifier.verify(token(first, "first", ISSUER));

      // a failure later does not take the known keys away
      failing = true;
      time.addAndGet(Auth0KeyProvider.RELOAD_PERIOD_MILLIS);
      assertThatThrownBy(() -> verifier.verify(token(second, "second", ISSUER))).isInstanceOf(JWTVerificationException.class);
      verifier.verify(token(first, "first", ISSUER));
   }

   @Test
   public void issuerIsTheDomainWithSchemeAndSlash() {
      assertThat(AuthenticationControllerProvider.issuer("lumeer.eu.auth0.com")).isEqualTo("https://lumeer.eu.auth0.com/");
      assertThat(AuthenticationControllerProvider.issuer(" https://lumeer.eu.auth0.com/ ")).isEqualTo("https://lumeer.eu.auth0.com/");
   }

   @Test
   public void keysThatCannotBeUsedAreLeftOut() throws Exception {
      final JSONObject jwks = (JSONObject) new JSONParser().parse("{\"keys\": ["
            + "{\"kty\": \"RSA\", \"use\": \"sig\", \"kid\": \"broken\", \"x5c\": [\"bm90IGEgY2VydGlmaWNhdGU=\"]},"
            + "{\"kty\": \"RSA\", \"use\": \"enc\", \"kid\": \"encryption\", \"x5c\": [\"AAAA\"]},"
            + "{\"kty\": \"EC\", \"kid\": \"curve\"},"
            + "{\"kty\": \"RSA\", \"x5c\": []},"
            + "\"nonsense\"]}");

      assertThat(AuthenticationControllerProvider.readKeys(jwks)).isEmpty();
      assertThat(AuthenticationControllerProvider.readKeys(new JSONObject())).isEmpty();
      assertThat(AuthenticationControllerProvider.readKeys(null)).isEmpty();
   }

   private static String token(final KeyPair keys, final String keyId, final String issuer) {
      return JWT.create().withKeyId(keyId).withIssuer(issuer).withSubject("auth0|user").withExpiresAt(Instant.now().plusSeconds(3600))
                .sign(Algorithm.RSA256(null, (RSAPrivateKey) keys.getPrivate()));
   }
}
