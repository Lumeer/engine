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

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import jakarta.servlet.http.HttpServletRequest;

import org.apache.commons.lang3.StringUtils;

/**
 * Decides which origins may call the engine from a browser.
 *
 * Credentialed cross-origin access is given only to the exactly matching origins of the allow-list
 * ({@link #ALLOWED_ORIGINS_KEY}). The login-free public routes answer any other origin without credentials.
 * Unless the switch ({@link #ENFORCE_KEY}) is explicitly set to false, other origins get no CORS headers.
 * With the switch set to false (report-only mode), other origins are served as before the allow-list existed
 * and logged, with the exception of the auth endpoints that are never served to an unlisted origin.
 * An unlisted origin refused on the auth endpoints is logged in both modes, a user interface served from
 * an origin missing on the list cannot log anybody in.
 */
public class CorsPolicy {

   /** comma-separated list of exact origins (e.g. https://app.example.com), missing or empty means no origin */
   public static final String ALLOWED_ORIGINS_KEY = "cors_allowed_origins";

   /** only an explicit false switches to the report-only mode, a missing value means enforce */
   public static final String ENFORCE_KEY = "cors_enforce";

   /** the largest number of logged origins remembered to log each of them only once, shared by both logs */
   static final int MAX_REPORTED_ORIGINS = 1000;

   // the two logs of origins out of the allow-list, an origin can appear once in each of them
   private static final String REPORT_ONLY_LOG = "report-only";
   private static final String AUTH_REFUSAL_LOG = "auth-refusal";

   private static final int MAX_REPORTED_ORIGIN_LENGTH = 256;

   private static final Logger log = Logger.getLogger(CorsPolicy.class.getName());

   // scheme://host[:port], nothing else
   private static final Pattern ORIGIN_PATTERN = Pattern.compile("^[a-z][a-z0-9+.-]*://[^/?#@\\s,*]+$");

   public enum Decision {
      /** no CORS headers, a browser refuses to hand the response over to the calling page */
      NONE,
      /** the origin is on the allow-list: it is echoed and credentials are allowed */
      ALLOW_LISTED,
      /** a public route called from an origin out of the allow-list: any origin, no credentials */
      PUBLIC,
      /** report-only mode and an origin out of the allow-list: the answer sent before the allow-list existed */
      REPORT_ONLY
   }

   private final Set<String> allowedOrigins;
   private final boolean enforced;
   private final Set<String> reportedOrigins = ConcurrentHashMap.newKeySet();
   private final AtomicBoolean limitReported = new AtomicBoolean(false);

   /**
    * @param allowedOriginsConfig
    *       comma-separated list of origins, null or empty for none.
    * @param enforceConfig
    *       the value of the switch, anything but false (in any case) means enforce.
    */
   public CorsPolicy(final String allowedOriginsConfig, final String enforceConfig) {
      this.allowedOrigins = Collections.unmodifiableSet(parseOrigins(allowedOriginsConfig));
      this.enforced = enforceConfig == null || !"false".equalsIgnoreCase(enforceConfig.trim());
   }

   /**
    * Creates the policy from the configured values and logs the effective mode and list.
    */
   public static CorsPolicy fromConfiguration(final Optional<String> allowedOriginsConfig, final Optional<String> enforceConfig) {
      final CorsPolicy policy = new CorsPolicy(allowedOriginsConfig.orElse(null), enforceConfig.orElse(null));
      log.info(String.format("CORS allow-list mode: %s, allowed origins: %s", policy.enforced ? "enforce" : "report-only", policy.allowedOrigins));
      return policy;
   }

   private static Set<String> parseOrigins(final String config) {
      final Set<String> origins = new LinkedHashSet<>();
      if (config == null) {
         return origins;
      }

      Arrays.stream(config.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(entry -> {
         final String origin = StringUtils.stripEnd(entry.toLowerCase(Locale.ROOT), "/");

         if (ORIGIN_PATTERN.matcher(origin).matches()) {
            origins.add(origin);
         } else {
            log.log(Level.WARNING, String.format("Ignoring the value '%s' of %s, it is not an origin (scheme://host[:port]).", entry, ALLOWED_ORIGINS_KEY));
         }
      });

      return origins;
   }

   /**
    * Checks whether the origin is on the allow-list. The value must match a configured origin exactly
    * (scheme, host and port as a browser sends them), a missing origin is never on the list.
    *
    * @param origin
    *       the value of the Origin request header.
    * @return whether the origin is on the allow-list.
    */
   public boolean isAllowedOrigin(final String origin) {
      return origin != null && allowedOrigins.contains(origin);
   }

   /**
    * @return true when the origins out of the allow-list are refused, false in the report-only mode.
    */
   public boolean isEnforced() {
      return enforced;
   }

   public Set<String> getAllowedOrigins() {
      return allowedOrigins;
   }

   /**
    * Decides how to answer the request of the given origin. Logs the origin (once) when it is served
    * only because of the report-only mode, or when it is refused on the auth endpoints.
    */
   public Decision decide(final HttpServletRequest req) {
      return decide(req.getHeader(AuthCsrfCheck.ORIGIN_HEADER), () -> isPublicPath(req), () -> isAuthEndpoint(req));
   }

   Decision decide(final String origin, final boolean publicPath, final boolean authEndpoint) {
      return decide(origin, () -> publicPath, () -> authEndpoint);
   }

   // the path is looked at only when the origin does not decide
   private Decision decide(final String origin, final BooleanSupplier publicPath, final BooleanSupplier authEndpoint) {
      if (origin == null || origin.isEmpty()) {
         return Decision.NONE;
      }

      if (isAllowedOrigin(origin)) {
         return Decision.ALLOW_LISTED;
      }

      if (authEndpoint.getAsBoolean()) { // never report-only
         final String refused = firstSeen(AUTH_REFUSAL_LOG, origin);
         if (refused != null) {
            log.warning(String.format("CORS: origin '%s' is not in %s and is refused on the auth endpoints.", refused, ALLOWED_ORIGINS_KEY));
         }
         return Decision.NONE;
      }

      if (!enforced) {
         report(origin);
         return Decision.REPORT_ONLY;
      }

      return publicPath.getAsBoolean() ? Decision.PUBLIC : Decision.NONE;
   }

   private void report(final String origin) {
      final String reported = firstSeen(REPORT_ONLY_LOG, origin);
      if (reported != null) {
         log.warning(String.format("CORS report-only: origin '%s' is not in %s and would be refused in the enforce mode.", reported, ALLOWED_ORIGINS_KEY));
      }
   }

   /**
    * Remembers the origin as written to the given log.
    *
    * @return the origin in the form safe to be logged when it is to be logged now, null when it was logged already,
    *       when it does not look like an origin, or when no more origins are remembered.
    */
   private String firstSeen(final String logName, final String origin) {
      // anybody can send any number of values of any length, the memory and the log must stay bounded
      // and only what a browser can send as an origin may take a place
      if (!ORIGIN_PATTERN.matcher(origin).matches()) {
         return null;
      }

      final String reported = origin.length() > MAX_REPORTED_ORIGIN_LENGTH ? origin.substring(0, MAX_REPORTED_ORIGIN_LENGTH) : origin;
      if (reportedOrigins.size() >= MAX_REPORTED_ORIGINS || !reportedOrigins.add(logName + " " + reported)) {
         return null;
      }

      if (reportedOrigins.size() >= MAX_REPORTED_ORIGINS && limitReported.compareAndSet(false, true)) {
         log.warning(String.format("CORS: the limit of %d reported origins was reached, further origins are not reported until restart.", MAX_REPORTED_ORIGINS));
      }

      return reported.replaceAll("[^\\x21-\\x7e]", "?");
   }

   /**
    * Checks whether the request goes to the routes served without any login to any origin:
    * the public view (the same check as in {@link PublicViewFilter}) and the public templates.
    */
   public static boolean isPublicPath(final HttpServletRequest req) {
      return PublicViewFilter.isPublicView(req) || (req.getPathInfo() != null && req.getPathInfo().startsWith("/templates/"));
   }

   /**
    * Checks whether the request goes to the auth REST resource (login code exchange, token refresh…).
    */
   public static boolean isAuthEndpoint(final HttpServletRequest req) {
      final String path = req.getPathInfo();
      return path != null && (path.equals("/auth") || path.startsWith("/auth/"));
   }
}
