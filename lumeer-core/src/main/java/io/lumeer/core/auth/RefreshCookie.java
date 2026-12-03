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

import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.apache.commons.lang3.StringUtils;

/**
 * The cookie that keeps the Auth0 refresh token of a browser out of reach of the scripts of the page.
 *
 * The value is a signed envelope: the refresh token, whether the user chose to stay signed in (persistent),
 * the time of the login, the time of the last refresh and the lifetime of the access token issued by it.
 * It is signed with HMAC by the key of {@link RequestSigner}, which must be the same on all nodes.
 * The envelope is not encrypted, the cookie is HttpOnly and its content is of use only together with the secret of the Auth0 client.
 */
public class RefreshCookie {

   public static final String NAME_KEY = "auth_cookie_name";

   /** only an explicit false drops the Secure attribute (local development on plain http) */
   public static final String SECURE_KEY = "auth_cookie_secure";

   /** minutes without a refresh after which a session that is not persistent ends */
   public static final String INACTIVITY_MINUTES_KEY = "auth_session_inactivity_minutes";

   /** days after the login when any session ends, must match the absolute lifetime of refresh tokens in the Auth0 tenant */
   public static final String ABSOLUTE_LIFETIME_DAYS_KEY = "auth_session_absolute_lifetime_days";

   public static final String DEFAULT_NAME = "__Host-lumeer_rt";
   public static final long DEFAULT_INACTIVITY_MINUTES = 30; // the default session timeout of the user interface
   public static final long DEFAULT_ABSOLUTE_LIFETIME_DAYS = 30;

   private static final String VERSION = "v1";
   private static final String ALGORITHM = "HmacSHA256";
   // keeps the signature apart from anything else signed with the same key
   private static final String SIGNATURE_CONTEXT = "lumeer-refresh-cookie\n";
   private static final int MAX_VALUE_LENGTH = 4096;
   private static final int PARTS = 7;

   private static final Pattern COOKIE_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");
   private static final Pattern NUMBER = Pattern.compile("[0-9]{1,15}");
   private static final Pattern SETTING = Pattern.compile("[0-9]{1,6}");

   private static final Logger log = Logger.getLogger(RefreshCookie.class.getName());
   private static final Set<String> warnings = ConcurrentHashMap.newKeySet();

   public enum Validity {
      VALID,
      /** the absolute lifetime of the session passed */
      LIFETIME_REACHED,
      /** a session that is not persistent was not refreshed for longer than the inactivity limit allows */
      INACTIVE
   }

   /**
    * The content of the envelope. All times are in seconds.
    */
   public static final class Session {

      private final String refreshToken;
      private final boolean persistent;
      private final long issuedAt;
      private final long lastRefresh;
      private final long accessTokenLifetime;

      /**
       * @param refreshToken
       *       the Auth0 refresh token.
       * @param persistent
       *       whether the session survives the restart of the browser.
       * @param issuedAt
       *       the time of the login, seconds since the epoch.
       * @param lastRefresh
       *       the time the last access token was issued, seconds since the epoch.
       * @param accessTokenLifetime
       *       the lifetime of the last access token in seconds.
       */
      public Session(final String refreshToken, final boolean persistent, final long issuedAt, final long lastRefresh, final long accessTokenLifetime) {
         this.refreshToken = refreshToken;
         this.persistent = persistent;
         this.issuedAt = issuedAt;
         this.lastRefresh = lastRefresh;
         this.accessTokenLifetime = Math.max(0, accessTokenLifetime);
      }

      public String getRefreshToken() {
         return refreshToken;
      }

      public boolean isPersistent() {
         return persistent;
      }

      public long getIssuedAt() {
         return issuedAt;
      }

      public long getLastRefresh() {
         return lastRefresh;
      }

      public long getAccessTokenLifetime() {
         return accessTokenLifetime;
      }

      @Override
      public String toString() {
         return "Session{persistent=" + persistent + ", issuedAt=" + issuedAt + ", lastRefresh=" + lastRefresh + "}"; // never the token
      }
   }

   private final String name;
   private final boolean secure;
   private final Duration inactivityLimit;
   private final Duration absoluteLifetime;
   private final String signingKey;

   /**
    * @param signingKey
    *       the HMAC key, null or empty when it is not configured: nothing can be signed or read then.
    */
   public RefreshCookie(final String name, final boolean secure, final Duration inactivityLimit, final Duration absoluteLifetime, final String signingKey) {
      this.name = name;
      this.secure = secure;
      this.inactivityLimit = inactivityLimit;
      this.absoluteLifetime = absoluteLifetime;
      this.signingKey = StringUtils.defaultIfEmpty(signingKey, null);
   }

   /**
    * Reads the settings straight from the property file. A missing or unusable value gives the secure default.
    */
   public static RefreshCookie fromConfiguration(final DefaultConfigurationProducer configuration) {
      String name = StringUtils.trimToNull(configuration.get(NAME_KEY));
      if (name == null) {
         name = DEFAULT_NAME;
      } else if (!COOKIE_NAME.matcher(name).matches()) {
         warnOnce(String.format("The value of %s is not a cookie name, using %s.", NAME_KEY, DEFAULT_NAME));
         name = DEFAULT_NAME;
      }

      final String secureValue = StringUtils.trimToNull(configuration.get(SECURE_KEY));
      final boolean secure = !"false".equalsIgnoreCase(secureValue);
      if (!secure && name.startsWith("__Host-")) {
         warnOnce(String.format("Browsers refuse a cookie with the __Host- prefix and without the Secure attribute, set %s to a name without the prefix when %s is false.", NAME_KEY, SECURE_KEY));
      }

      return new RefreshCookie(name, secure,
            Duration.ofMinutes(positive(configuration.get(INACTIVITY_MINUTES_KEY), INACTIVITY_MINUTES_KEY, DEFAULT_INACTIVITY_MINUTES)),
            Duration.ofDays(positive(configuration.get(ABSOLUTE_LIFETIME_DAYS_KEY), ABSOLUTE_LIFETIME_DAYS_KEY, DEFAULT_ABSOLUTE_LIFETIME_DAYS)),
            configuration.get(DefaultConfigurationProducer.SIGNING_SECRET));
   }

   private static long positive(final String value, final String key, final long defaultValue) {
      final String trimmed = StringUtils.trimToNull(value);
      if (trimmed == null) {
         return defaultValue;
      }

      if (SETTING.matcher(trimmed).matches() && Long.parseLong(trimmed) > 0) {
         return Long.parseLong(trimmed);
      }

      warnOnce(String.format("The value of %s is not a positive number, using %d.", key, defaultValue));
      return defaultValue;
   }

   private static void warnOnce(final String message) {
      if (warnings.add(message)) {
         log.warning(message);
      }
   }

   /**
    * @return whether the signing key is present, nothing can be signed or read without it.
    */
   public boolean isConfigured() {
      return signingKey != null;
   }

   public String getName() {
      return name;
   }

   public boolean isSecure() {
      return secure;
   }

   public Duration getInactivityLimit() {
      return inactivityLimit;
   }

   public Duration getAbsoluteLifetime() {
      return absoluteLifetime;
   }

   /**
    * @return the signed envelope to be used as the value of the cookie.
    * @throws IllegalStateException
    *       when the signing key is not configured.
    */
   public String encode(final Session session) {
      final String content = String.join(".",
            VERSION,
            session.isPersistent() ? "1" : "0",
            Long.toString(session.getIssuedAt()),
            Long.toString(session.getLastRefresh()),
            Long.toString(session.getAccessTokenLifetime()),
            Base64.getUrlEncoder().withoutPadding().encodeToString(session.getRefreshToken().getBytes(StandardCharsets.UTF_8)));

      return content + "." + signature(content);
   }

   /**
    * Reads the envelope.
    *
    * @param value
    *       the value of the cookie.
    * @return the content, or null when the value is not an envelope signed by the configured key.
    */
   public Session decode(final String value) {
      if (signingKey == null || value == null || value.isEmpty() || value.length() > MAX_VALUE_LENGTH) {
         return null;
      }

      final int signatureStart = value.lastIndexOf('.');
      if (signatureStart <= 0) {
         return null;
      }

      // nothing of the content is used before the signature is checked
      final String content = value.substring(0, signatureStart);
      final byte[] expected = signature(content).getBytes(StandardCharsets.UTF_8);
      if (!MessageDigest.isEqual(expected, value.substring(signatureStart + 1).getBytes(StandardCharsets.UTF_8))) {
         return null;
      }

      final String[] parts = value.split("\\.", -1);
      if (parts.length != PARTS || !VERSION.equals(parts[0]) || !("0".equals(parts[1]) || "1".equals(parts[1]))
            || !NUMBER.matcher(parts[2]).matches() || !NUMBER.matcher(parts[3]).matches() || !NUMBER.matcher(parts[4]).matches()) {
         return null;
      }

      final String refreshToken;
      try {
         refreshToken = new String(Base64.getUrlDecoder().decode(parts[5]), StandardCharsets.UTF_8);
      } catch (IllegalArgumentException e) {
         return null;
      }
      if (refreshToken.isEmpty()) {
         return null;
      }

      return new Session(refreshToken, "1".equals(parts[1]), Long.parseLong(parts[2]), Long.parseLong(parts[3]), Long.parseLong(parts[4]));
   }

   /**
    * Checks the age of the session.
    */
   public Validity check(final Session session, final Instant now) {
      if (remainingLifetime(session, now) <= 0) {
         return Validity.LIFETIME_REACHED;
      }

      // the user interface refreshes a session that is not persistent only while the user is active,
      // an idle one is at most the lifetime of its access token behind
      if (!session.isPersistent() && now.getEpochSecond() - session.getLastRefresh() > inactivityLimit.getSeconds() + session.getAccessTokenLifetime()) {
         return Validity.INACTIVE;
      }

      return Validity.VALID;
   }

   private long remainingLifetime(final Session session, final Instant now) {
      return session.getIssuedAt() + absoluteLifetime.getSeconds() - now.getEpochSecond();
   }

   /**
    * @return the value of the Set-Cookie header that stores the session. A persistent session lives in the browser
    * until its absolute lifetime ends, any other one until the browser is closed.
    * @throws IllegalStateException
    *       when the signing key is not configured.
    */
   public String setCookieHeader(final Session session, final Instant now) {
      final StringBuilder header = new StringBuilder(name).append('=').append(encode(session));
      if (session.isPersistent()) {
         header.append("; Max-Age=").append(Math.max(0, remainingLifetime(session, now)));
      }
      return appendAttributes(header).toString();
   }

   /**
    * @return the value of the Set-Cookie header that removes the cookie from the browser.
    */
   public String clearCookieHeader() {
      return appendAttributes(new StringBuilder(name).append("=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT")).toString();
   }

   // no Domain: the cookie belongs to the host of the engine only, as the __Host- prefix requires
   private StringBuilder appendAttributes(final StringBuilder header) {
      header.append("; Path=/");
      if (secure) {
         header.append("; Secure");
      }
      return header.append("; HttpOnly; SameSite=Strict");
   }

   private String signature(final String content) {
      if (signingKey == null) {
         throw new IllegalStateException("Signing secret (" + DefaultConfigurationProducer.SIGNING_SECRET + ") is not configured");
      }

      try {
         final Mac mac = Mac.getInstance(ALGORITHM);
         mac.init(new SecretKeySpec(signingKey.getBytes(StandardCharsets.UTF_8), ALGORITHM));
         final byte[] digest = mac.doFinal((SIGNATURE_CONTEXT + content).getBytes(StandardCharsets.UTF_8));
         return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
      } catch (GeneralSecurityException e) {
         throw new IllegalStateException("Unable to sign the refresh cookie", e);
      }
   }
}
