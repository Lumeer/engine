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
 * What the caller of {@link Auth0IdentityRemover} supplies for the time an Auth0 rate limit makes the remover wait.
 */
public interface Auth0WaitHook {

   /**
    * Called repeatedly while the remover waits for a rate limit to reset, so that the caller can save its progress.
    */
   void waiting();

   /**
    * Asked after a wait, before the delete call is repeated.
    *
    * @param authId the Auth0 id about to be deleted
    * @return false when the identity must not be deleted anymore, e.g. a user holds it again
    */
   boolean mayStillDelete(final String authId);
}
