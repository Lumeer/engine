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
import com.auth0.json.auth.TokenHolder;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

/**
 * Talks to Auth0 through its SDK as the confidential client configured in {@link UserAuth0Utils}.
 */
@RequestScoped
public class SdkAuth0TokenGateway implements Auth0TokenGateway {

   @Inject
   private UserAuth0Utils userAuth0Utils;

   @Override
   public Tokens exchangeCode(final String code, final String codeVerifier) throws Auth0Exception {
      return tokens(userAuth0Utils.exchangeCode(code, codeVerifier));
   }

   @Override
   public Tokens refreshToken(final String refreshToken) throws Auth0Exception {
      return tokens(userAuth0Utils.refreshToken(refreshToken));
   }

   @Override
   public void revokeToken(final String refreshToken) throws Auth0Exception {
      userAuth0Utils.revokeRefreshToken(refreshToken);
   }

   private static Tokens tokens(final TokenHolder holder) {
      return new Tokens(holder.getAccessToken(), holder.getRefreshToken(), holder.getTokenType(), holder.getExpiresIn());
   }
}
