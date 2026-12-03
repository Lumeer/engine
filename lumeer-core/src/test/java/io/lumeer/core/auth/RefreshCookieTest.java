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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The signed envelope of the refresh cookie and the Set-Cookie header it travels in.
 */
public class RefreshCookieTest {

   private static final String NAME = "__Host-lumeer_rt";
   private static final String KEY = "unit-test-signing-key-0123456789";
   private static final String TOKEN = "v1.MRrT-refresh_token.value~with+chars/=";
   private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");
   private static final long NOW_S = NOW.getEpochSecond();
   private static final long DAY = 24 * 60 * 60;
   private static final long ACCESS_LIFETIME = 600;

   private final RefreshCookie cookie = new RefreshCookie(NAME, true, Duration.ofMinutes(30), Duration.ofDays(30), KEY);

   @Test
   public void envelopeRoundTrip() {
      final RefreshCookie.Session session = new RefreshCookie.Session(TOKEN, true, NOW_S - 100, NOW_S - 10, ACCESS_LIFETIME);

      final RefreshCookie.Session decoded = cookie.decode(cookie.encode(session));

      assertThat(decoded).isNotNull();
      assertThat(decoded.getRefreshToken()).isEqualTo(TOKEN);
      assertThat(decoded.isPersistent()).isTrue();
      assertThat(decoded.getIssuedAt()).isEqualTo(NOW_S - 100);
      assertThat(decoded.getLastRefresh()).isEqualTo(NOW_S - 10);
      assertThat(decoded.getAccessTokenLifetime()).isEqualTo(ACCESS_LIFETIME);

      final RefreshCookie.Session nonPersistent = cookie.decode(cookie.encode(new RefreshCookie.Session(TOKEN, false, NOW_S, NOW_S, ACCESS_LIFETIME)));
      assertThat(nonPersistent.isPersistent()).isFalse();
   }

   @Test
   public void envelopeIsVersionedAndSafeInCookieValue() {
      final String value = cookie.encode(session(false));

      assertThat(value).startsWith("v1.");
      assertThat(value).matches("[A-Za-z0-9._-]+");
      assertThat(value.length()).isLessThan(4000);
   }

   @Test
   public void changedPersistenceFlagIsRefused() {
      final String[] parts = cookie.encode(session(false)).split("\\.");
      assertThat(parts[1]).isEqualTo("0");
      parts[1] = "1";

      assertThat(cookie.decode(String.join(".", parts))).isNull();
   }

   @Test
   public void everyChangedPartIsRefused() {
      final String value = cookie.encode(session(true));
      final String[] original = value.split("\\.");

      for (int i = 0; i < original.length; i++) {
         final String[] parts = original.clone();
         parts[i] = parts[i].endsWith("1") ? parts[i].substring(0, parts[i].length() - 1) + "2" : parts[i].substring(0, parts[i].length() - 1) + "1";
         assertThat(cookie.decode(String.join(".", parts))).as("part " + i).isNull();
      }
      assertThat(cookie.decode(value)).isNotNull();
   }

   @Test
   public void signatureOfAnotherKeyIsRefused() {
      final RefreshCookie other = new RefreshCookie(NAME, true, Duration.ofMinutes(30), Duration.ofDays(30), KEY + "x");

      assertThat(cookie.decode(other.encode(session(true)))).isNull();
   }

   @Test
   public void envelopeSignedForAnotherTokenIsRefused() {
      final String[] mine = cookie.encode(session(true)).split("\\.");
      final String[] foreign = cookie.encode(new RefreshCookie.Session("another-token", true, NOW_S - 100, NOW_S - 10, ACCESS_LIFETIME)).split("\\.");
      // the token of one envelope with the signature of another one
      mine[mine.length - 1] = foreign[foreign.length - 1];

      assertThat(cookie.decode(String.join(".", mine))).isNull();
   }

   @Test
   public void malformedAndTruncatedValuesAreRefused() {
      final String value = cookie.encode(session(true));
      final List<String> values = Arrays.asList(
            null, "", " ", "v1", "v1.", ".", "......", "garbage", "a.b.c.d.e.f.g",
            value.substring(0, value.length() - 1),
            value.substring(0, value.length() / 2),
            value.substring(0, value.lastIndexOf('.')),
            value.substring(1),
            value + ".x",
            value + "A",
            "v2" + value.substring(2),
            value.replace('.', ';'),
            "v1.1.x.y.600.dG9rZW4." + value.substring(value.lastIndexOf('.') + 1),
            "v1.1.-5.10.600.dG9rZW4.c2ln",
            "v1.1.99999999999999999999999999.10.600.dG9rZW4.c2ln",
            "v1.1.10.10.600.%%%.c2ln",
            "x".repeat(10_000)
      );

      for (final String v : values) {
         assertThat(cookie.decode(v)).as(String.valueOf(v == null ? null : v.length())).isNull();
      }
   }

   @Test
   public void sessionCookieHasAllAttributesAndNoMaxAge() {
      final RefreshCookie.Session session = session(false);

      final String header = cookie.setCookieHeader(session, NOW);

      assertThat(header).startsWith(NAME + "=" + cookie.encode(session) + ";");
      assertThat(attributes(header)).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/");
      assertThat(header.toLowerCase()).doesNotContain("domain").doesNotContain("max-age").doesNotContain("expires");
   }

   @Test
   public void persistentCookieLivesForTheRemainingAbsoluteLifetime() {
      final RefreshCookie.Session fresh = new RefreshCookie.Session(TOKEN, true, NOW_S, NOW_S, ACCESS_LIFETIME);
      assertThat(maxAge(cookie.setCookieHeader(fresh, NOW))).isEqualTo(30 * DAY);

      final RefreshCookie.Session old = new RefreshCookie.Session(TOKEN, true, NOW_S - 29 * DAY, NOW_S, ACCESS_LIFETIME);
      final String header = cookie.setCookieHeader(old, NOW);
      assertThat(maxAge(header)).isEqualTo(DAY);
      assertThat(attributes(header)).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/");
      assertThat(header.toLowerCase()).doesNotContain("domain");
   }

   @Test
   public void persistentCookieNeverOutlivesTheAbsoluteLifetime() {
      final RefreshCookie.Session lastSecond = new RefreshCookie.Session(TOKEN, true, NOW_S - 30 * DAY + 1, NOW_S, ACCESS_LIFETIME);
      assertThat(maxAge(cookie.setCookieHeader(lastSecond, NOW))).isEqualTo(1);

      // an envelope past its lifetime must not produce a living cookie
      final RefreshCookie.Session expired = new RefreshCookie.Session(TOKEN, true, NOW_S - 31 * DAY, NOW_S, ACCESS_LIFETIME);
      assertThat(maxAge(cookie.setCookieHeader(expired, NOW))).isZero();
   }

   @Test
   public void secureAttributeIsOmittedOnlyWhenSwitchedOff() {
      final RefreshCookie insecure = new RefreshCookie("lumeer_rt", false, Duration.ofMinutes(30), Duration.ofDays(30), KEY);

      final String header = insecure.setCookieHeader(session(false), NOW);

      assertThat(header).startsWith("lumeer_rt=");
      assertThat(attributes(header)).contains("HttpOnly", "SameSite=Strict", "Path=/").doesNotContain("Secure");
      assertThat(attributes(insecure.clearCookieHeader())).doesNotContain("Secure");
   }

   @Test
   public void clearingCookieKeepsTheAttributes() {
      final String header = cookie.clearCookieHeader();

      assertThat(header).startsWith(NAME + "=;");
      assertThat(maxAge(header)).isZero();
      assertThat(attributes(header)).contains("HttpOnly", "Secure", "SameSite=Strict", "Path=/");
      assertThat(header.toLowerCase()).doesNotContain("domain");
   }

   @Test
   public void nonPersistentSessionEndsAfterInactivityLimitPlusAccessTokenLifetime() {
      final long limit = 30 * 60 + ACCESS_LIFETIME;

      assertThat(cookie.check(new RefreshCookie.Session(TOKEN, false, NOW_S - DAY, NOW_S - limit, ACCESS_LIFETIME), NOW)).isEqualTo(RefreshCookie.Validity.VALID);
      assertThat(cookie.check(new RefreshCookie.Session(TOKEN, false, NOW_S - DAY, NOW_S - limit - 1, ACCESS_LIFETIME), NOW)).isEqualTo(RefreshCookie.Validity.INACTIVE);
      // the same age is fine for a persistent session
      assertThat(cookie.check(new RefreshCookie.Session(TOKEN, true, NOW_S - DAY, NOW_S - limit - 1, ACCESS_LIFETIME), NOW)).isEqualTo(RefreshCookie.Validity.VALID);
      assertThat(cookie.check(new RefreshCookie.Session(TOKEN, true, NOW_S - 20 * DAY, NOW_S - 10 * DAY, ACCESS_LIFETIME), NOW)).isEqualTo(RefreshCookie.Validity.VALID);
   }

   @Test
   public void anySessionEndsWithTheAbsoluteLifetime() {
      for (final boolean persistent : new boolean[] { true, false }) {
         assertThat(cookie.check(new RefreshCookie.Session(TOKEN, persistent, NOW_S - 30 * DAY + 1, NOW_S, ACCESS_LIFETIME), NOW)).isEqualTo(RefreshCookie.Validity.VALID);
         assertThat(cookie.check(new RefreshCookie.Session(TOKEN, persistent, NOW_S - 30 * DAY, NOW_S, ACCESS_LIFETIME), NOW)).isEqualTo(RefreshCookie.Validity.LIFETIME_REACHED);
         assertThat(cookie.check(new RefreshCookie.Session(TOKEN, persistent, NOW_S - 300 * DAY, NOW_S, ACCESS_LIFETIME), NOW)).isEqualTo(RefreshCookie.Validity.LIFETIME_REACHED);
      }
   }

   @Test
   public void missingKeysGiveTheSecureDefaults() {
      final DefaultConfigurationProducer configuration = mock(DefaultConfigurationProducer.class);
      when(configuration.get("signing_secret")).thenReturn(KEY);

      final RefreshCookie defaults = RefreshCookie.fromConfiguration(configuration);

      assertThat(defaults.getName()).isEqualTo("__Host-lumeer_rt");
      assertThat(defaults.isSecure()).isTrue();
      assertThat(defaults.getInactivityLimit()).isEqualTo(Duration.ofMinutes(30));
      assertThat(defaults.getAbsoluteLifetime()).isEqualTo(Duration.ofDays(30));
      assertThat(defaults.isConfigured()).isTrue();
   }

   @Test
   public void configuredValuesAreUsed() {
      final DefaultConfigurationProducer configuration = mock(DefaultConfigurationProducer.class);
      when(configuration.get("signing_secret")).thenReturn(KEY);
      when(configuration.get("auth_cookie_name")).thenReturn(" lumeer_rt ");
      when(configuration.get("auth_cookie_secure")).thenReturn("false");
      when(configuration.get("auth_session_inactivity_minutes")).thenReturn("45");
      when(configuration.get("auth_session_absolute_lifetime_days")).thenReturn("7");

      final RefreshCookie configured = RefreshCookie.fromConfiguration(configuration);

      assertThat(configured.getName()).isEqualTo("lumeer_rt");
      assertThat(configured.isSecure()).isFalse();
      assertThat(configured.getInactivityLimit()).isEqualTo(Duration.ofMinutes(45));
      assertThat(configured.getAbsoluteLifetime()).isEqualTo(Duration.ofDays(7));
      // the same key on another node reads the envelope
      assertThat(new RefreshCookie("lumeer_rt", false, Duration.ofMinutes(45), Duration.ofDays(7), KEY).decode(configured.encode(session(true)))).isNotNull();
   }

   @Test
   public void unusableValuesFallBackToTheSecureDefaults() {
      final DefaultConfigurationProducer configuration = mock(DefaultConfigurationProducer.class);
      when(configuration.get("signing_secret")).thenReturn(KEY);
      when(configuration.get("auth_cookie_name")).thenReturn("bad name; Domain=evil.test");
      when(configuration.get("auth_cookie_secure")).thenReturn("no");
      when(configuration.get("auth_session_inactivity_minutes")).thenReturn("-3");
      when(configuration.get("auth_session_absolute_lifetime_days")).thenReturn("soon");

      final RefreshCookie fallback = RefreshCookie.fromConfiguration(configuration);

      assertThat(fallback.getName()).isEqualTo("__Host-lumeer_rt");
      // only an explicit false switches the attribute off
      assertThat(fallback.isSecure()).isTrue();
      assertThat(fallback.getInactivityLimit()).isEqualTo(Duration.ofMinutes(30));
      assertThat(fallback.getAbsoluteLifetime()).isEqualTo(Duration.ofDays(30));
   }

   @Test
   public void withoutSigningKeyNothingIsSignedOrAccepted() {
      final String value = cookie.encode(session(true));

      for (final String key : new String[] { null, "" }) {
         final DefaultConfigurationProducer configuration = mock(DefaultConfigurationProducer.class);
         when(configuration.get("signing_secret")).thenReturn(key);
         final RefreshCookie unsigned = RefreshCookie.fromConfiguration(configuration);

         assertThat(unsigned.isConfigured()).isFalse();
         assertThat(unsigned.decode(value)).isNull();
         assertThatThrownBy(() -> unsigned.encode(session(true))).isInstanceOf(IllegalStateException.class);
         assertThatThrownBy(() -> unsigned.setCookieHeader(session(true), NOW)).isInstanceOf(IllegalStateException.class);
      }
   }

   @Test
   public void sessionDoesNotPrintTheToken() {
      assertThat(session(true).toString()).doesNotContain(TOKEN);
   }

   private RefreshCookie.Session session(final boolean persistent) {
      return new RefreshCookie.Session(TOKEN, persistent, NOW_S - 100, NOW_S - 10, ACCESS_LIFETIME);
   }

   private static List<String> attributes(final String header) {
      return Arrays.stream(header.split(";")).skip(1).map(String::trim).collect(Collectors.toList());
   }

   private static long maxAge(final String header) {
      return attributes(header).stream().filter(a -> a.startsWith("Max-Age=")).map(a -> Long.parseLong(a.substring(8))).findFirst().orElseThrow();
   }
}
