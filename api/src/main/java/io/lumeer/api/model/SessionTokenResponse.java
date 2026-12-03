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
package io.lumeer.api.model;

/**
 * The answer of the cookie-based auth endpoints. Unlike {@link TokenResponse} it has no place for a refresh token,
 * which stays in the HttpOnly cookie and never gets to the page.
 */
public class SessionTokenResponse {

   private final String accessToken;
   private final String tokenType;
   private final long expiresIn;
   private final boolean persistent;

   /**
    * @param expiresIn
    *       the lifetime of the access token in seconds.
    * @param persistent
    *       whether the session survives the restart of the browser ("stay signed in").
    */
   public SessionTokenResponse(final String accessToken, final String tokenType, final long expiresIn, final boolean persistent) {
      this.accessToken = accessToken;
      this.tokenType = tokenType;
      this.expiresIn = expiresIn;
      this.persistent = persistent;
   }

   public String getAccessToken() {
      return this.accessToken;
   }

   public String getTokenType() {
      return this.tokenType;
   }

   public long getExpiresIn() {
      return this.expiresIn;
   }

   public boolean isPersistent() {
      return this.persistent;
   }
}
