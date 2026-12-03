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

import com.auth0.exception.Auth0Exception;

/**
 * The calls the auth endpoints make to Auth0 on behalf of a user session.
 */
public interface Auth0TokenGateway {

   /**
    * Exchanges the authorization code for tokens.
    *
    * @param code
    *       the authorization code from the login callback.
    * @param codeVerifier
    *       the PKCE verifier, null when the login did not use PKCE.
    */
   Tokens exchangeCode(final String code, final String codeVerifier) throws Auth0Exception;

   /**
    * Obtains a new access token. The refresh token of the answer is null unless Auth0 rotated it.
    */
   Tokens refreshToken(final String refreshToken) throws Auth0Exception;

   /**
    * Revokes the refresh token.
    */
   void revokeToken(final String refreshToken) throws Auth0Exception;

   /**
    * The tokens Auth0 answered with.
    */
   final class Tokens {

      private final String accessToken;
      private final String refreshToken;
      private final String tokenType;
      private final long expiresIn;

      /**
       * @param expiresIn
       *       the lifetime of the access token in seconds.
       */
      public Tokens(final String accessToken, final String refreshToken, final String tokenType, final long expiresIn) {
         this.accessToken = accessToken;
         this.refreshToken = refreshToken;
         this.tokenType = tokenType;
         this.expiresIn = expiresIn;
      }

      public String getAccessToken() {
         return accessToken;
      }

      public String getRefreshToken() {
         return refreshToken;
      }

      public String getTokenType() {
         return tokenType;
      }

      public long getExpiresIn() {
         return expiresIn;
      }

      @Override
      public String toString() {
         return "Tokens{expiresIn=" + expiresIn + "}"; // never the tokens
      }
   }
}
