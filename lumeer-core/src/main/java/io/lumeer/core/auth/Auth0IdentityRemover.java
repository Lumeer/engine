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
 * Deletes Auth0 identities outside of a user session, e.g. from a background job.
 */
public interface Auth0IdentityRemover {

   /**
    * Verifies that identities can be deleted, without deleting anything.
    *
    * @throws Auth0PrecheckException when Auth0 cannot be reached with the permission to delete users
    */
   void precheck() throws Auth0PrecheckException;

   /**
    * Deletes one Auth0 identity. Waits when Auth0 limits the rate of calls.
    *
    * @param authId the Auth0 id of the identity
    * @param waitHook notified during a wait and asked before the call is repeated after it
    * @return removed, failed with a message, or skipped
    */
   Auth0RemovalResult deleteIdentity(final String authId, final Auth0WaitHook waitHook);

   /**
    * Only the explicit security-off switch disables the removal. Missing configuration fails the precheck instead.
    */
   static Auth0IdentityRemover forConfiguration(final Auth0RemoverConfiguration configuration) {
      if (configuration.isSecurityOff()) {
         return new DisabledAuth0IdentityRemover();
      }

      return new ManagementApiIdentityRemover(configuration);
   }
}
