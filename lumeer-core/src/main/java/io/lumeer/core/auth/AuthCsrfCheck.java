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

/**
 * The CSRF defence of the auth endpoints that read or set the refresh cookie.
 *
 * A request passes when it carries the custom header ({@link #HEADER}, a cross-site page cannot add it without
 * a CORS preflight) and comes either from an origin on the allow-list of {@link CorsPolicy}, or from the origin
 * of the engine itself as the browser states in Sec-Fetch-Site. A same-site request passes only with
 * an allow-listed origin.
 */
public final class AuthCsrfCheck {

   /** the request header the user interface adds to every call of the cookie-based auth endpoints, with any non-empty value */
   public static final String HEADER = "X-Lumeer-Auth";

   public static final String ORIGIN_HEADER = "Origin";

   public static final String FETCH_SITE_HEADER = "Sec-Fetch-Site";

   private static final String SAME_ORIGIN = "same-origin";

   private AuthCsrfCheck() {
   }

   /**
    * Tells the requests of the cookie-based user interface (new shape) from those of the older one
    * that sends the tokens in the query string (old shape).
    *
    * @param header
    *       the value of the {@link #HEADER} request header.
    */
   public static boolean isNewShape(final String header) {
      return header != null && !header.trim().isEmpty();
   }

   /**
    * @param header
    *       the value of the {@link #HEADER} request header.
    * @param origin
    *       the value of the Origin request header.
    * @param secFetchSite
    *       the value of the Sec-Fetch-Site request header.
    * @param policy
    *       the allow-list of origins.
    * @return whether the request may use the cookie-based auth endpoints.
    */
   public static boolean isAllowed(final String header, final String origin, final String secFetchSite, final CorsPolicy policy) {
      if (!isNewShape(header)) {
         return false;
      }

      return policy.isAllowedOrigin(origin) || SAME_ORIGIN.equals(secFetchSite);
   }
}
