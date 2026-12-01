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

import com.auth0.client.auth.AuthAPI;
import com.auth0.client.mgmt.ManagementAPI;
import com.auth0.exception.Auth0Exception;

/**
 * Talks to Auth0 through its SDK with one Management API client. Not thread-safe, to be used by one thread.
 */
class SdkAuth0ManagementGateway implements Auth0ManagementGateway {

   private final String domain;
   private final String backendClientId;
   private final String backendClientSecret;

   private AuthAPI authApi;
   private ManagementAPI managementApi;
   private String managementApiToken;

   SdkAuth0ManagementGateway(final String domain, final String backendClientId, final String backendClientSecret) {
      this.domain = domain;
      this.backendClientId = backendClientId;
      this.backendClientSecret = backendClientSecret;
   }

   @Override
   public String requestManagementToken() throws Auth0Exception {
      if (authApi == null) {
         authApi = new AuthAPI(domain, backendClientId, backendClientSecret);
      }

      return authApi.requestToken("https://" + domain + "/api/v2/").execute().getAccessToken();
   }

   @Override
   public void deleteUser(final String token, final String authId) throws Auth0Exception {
      if (managementApi == null) {
         managementApi = new ManagementAPI(domain, token);
      } else if (!token.equals(managementApiToken)) {
         // entities obtained from the client afterwards use the new token
         managementApi.setApiToken(token);
      }
      managementApiToken = token;

      managementApi.users().delete(authId).execute();
   }
}
