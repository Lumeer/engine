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
 * Everything {@link Auth0IdentityRemover} needs to know, captured where the configuration is available
 * so that the remover can work on a background thread.
 */
public final class Auth0RemoverConfiguration {

   private final String domain;
   private final String backendClientId;
   private final String backendClientSecret;
   private final boolean securityOff;
   private final boolean deletionEnabled;

   public Auth0RemoverConfiguration(final String domain, final String backendClientId, final String backendClientSecret, final boolean securityOff, final boolean deletionEnabled) {
      this.domain = domain;
      this.backendClientId = backendClientId;
      this.backendClientSecret = backendClientSecret;
      this.securityOff = securityOff;
      this.deletionEnabled = deletionEnabled;
   }

   public String getDomain() {
      return domain;
   }

   public String getBackendClientId() {
      return backendClientId;
   }

   public String getBackendClientSecret() {
      return backendClientSecret;
   }

   public boolean isSecurityOff() {
      return securityOff;
   }

   public boolean isDeletionEnabled() {
      return deletionEnabled;
   }

   @Override
   public String toString() {
      return "Auth0RemoverConfiguration{" +
            "domain='" + domain + '\'' +
            ", securityOff=" + securityOff +
            ", deletionEnabled=" + deletionEnabled +
            '}';
   }
}
