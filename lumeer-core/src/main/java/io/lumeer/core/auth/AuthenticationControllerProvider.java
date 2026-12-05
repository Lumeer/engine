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

import com.auth0.AuthenticationController;
import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTVerifier;
import com.auth0.jwt.algorithms.Algorithm;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.security.GeneralSecurityException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.HashMap;
import java.util.Map;
import jakarta.servlet.ServletConfig;

public abstract class AuthenticationControllerProvider {

   protected static AuthenticationController getInstance(ServletConfig config) throws UnsupportedEncodingException {
      String domain = config.getServletContext().getInitParameter("com.auth0.domain");
      String clientId = config.getServletContext().getInitParameter("com.auth0.clientId");
      String clientSecret = config.getServletContext().getInitParameter("com.auth0.clientSecret");

      return AuthenticationController.newBuilder(domain, clientId, clientSecret).build();
   }

   private static String readAll(Reader rd) throws IOException {
      StringBuilder sb = new StringBuilder();
      int cp;
      while ((cp = rd.read()) != -1) {
         sb.append((char) cp);
      }
      return sb.toString();
   }

   private static JSONObject readJsonFromUrl(String url) throws IOException, ParseException {
      // requests wait for the keys, an identity provider that does not answer must not hold them for long
      final URLConnection connection = URI.create(url).toURL().openConnection();
      connection.setConnectTimeout(5_000);
      connection.setReadTimeout(5_000);
      final InputStream is = connection.getInputStream();
      try {
         final BufferedReader rd = new BufferedReader(new InputStreamReader(is, Charset.forName("UTF-8")));
         final String jsonText = readAll(rd);
         final JSONParser parser = new JSONParser();
         final JSONObject json = (JSONObject) parser.parse(jsonText);
         return json;
      } finally {
         is.close();
      }
   }

   private static RSAPublicKey getPublicKeyFromCertificate(String certificate) throws GeneralSecurityException, IOException {
      CertificateFactory fact = CertificateFactory.getInstance("X.509");
      X509Certificate cer = (X509Certificate) fact.generateCertificate(new ByteArrayInputStream(certificate.getBytes("UTF-8")));
      return (RSAPublicKey) cer.getPublicKey();
   }

   /**
    * Creates the verifier of the tokens issued by the identity provider of the given domain.
    * A token is accepted only when it was issued by that domain and signed with the key its header names.
    * The keys are read when the first token comes, a failure to read them is tried again later.
    */
   protected static JWTVerifier getVerifier(final String domain) {
      if (domain == null || domain.trim().isEmpty()) {
         return null;
      }

      final String issuer = issuer(domain);
      final Auth0KeyProvider keyProvider = new Auth0KeyProvider(() -> readKeys(readJsonFromUrl(issuer + ".well-known/jwks.json")));

      return JWT.require(Algorithm.RSA256(keyProvider))
                .withIssuer(issuer)
                .acceptLeeway(60) // tolerate clock skew with Auth0 for exp, iat and nbf
                .build();
   }

   /**
    * @return the issuer in the tokens of the given domain: https://domain/
    */
   static String issuer(final String domain) {
      String host = domain.trim();
      if (host.startsWith("https://")) {
         host = host.substring("https://".length());
      }
      while (host.endsWith("/")) {
         host = host.substring(0, host.length() - 1);
      }
      return "https://" + host + "/";
   }

   /**
    * @param jwks
    *       the published key set of the identity provider.
    * @return the RSA signing keys of the set by their key id, a key that cannot be read is left out.
    */
   static Map<String, RSAPublicKey> readKeys(final JSONObject jwks) {
      final Map<String, RSAPublicKey> keys = new HashMap<>();
      final Object published = jwks == null ? null : jwks.get("keys");
      if (!(published instanceof JSONArray)) {
         return keys;
      }

      for (final Object entry : (JSONArray) published) {
         try {
            final JSONObject key = (JSONObject) entry;
            final Object keyId = key.get("kid");
            final Object use = key.get("use");
            final Object certificates = key.get("x5c");
            if (!(keyId instanceof String) || !"RSA".equals(key.get("kty")) || (use != null && !"sig".equals(use))
                  || !(certificates instanceof JSONArray) || ((JSONArray) certificates).isEmpty()) {
               continue;
            }
            keys.put((String) keyId, getPublicKeyFromCertificate(toPem((String) ((JSONArray) certificates).get(0))));
         } catch (Exception e) {
            // the other keys of the set can still be used
         }
      }

      return keys;
   }

   private static String toPem(final String certificate) {
      final StringBuilder sb = new StringBuilder("-----BEGIN CERTIFICATE-----\n");
      int i = 0;
      while (i < certificate.length()) {
         sb.append(certificate, i, Math.min(i + 64, certificate.length()));
         sb.append("\n");
         i += 64;
      }
      sb.append("-----END CERTIFICATE-----");
      return sb.toString();
   }
}
