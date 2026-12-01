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
 * An authentication identity of a user deleted by the user cleanup that was not deleted itself,
 * as it is listed for the administrators to delete it by hand.
 */
public class UserCleanupLeftover {

   public enum State {
      /** the deletion of the identity was refused or did not get through, see the error */
      FAILED,
      /** the run ended before it got to the identity */
      NOT_ATTEMPTED,
      /** the user cleanup is running and has not finished with the identity, the entry may disappear */
      PENDING
   }

   private final String authId;
   private final String userId;
   private final String email;
   private final State state;
   private final String error;
   private final Long createdAt;
   private final Long updatedAt;
   private final boolean inUse;

   public UserCleanupLeftover(final String authId, final String userId, final String email, final State state, final String error,
         final Long createdAt, final Long updatedAt, final boolean inUse) {
      this.authId = authId;
      this.userId = userId;
      this.email = email;
      this.state = state;
      this.error = error;
      this.createdAt = createdAt;
      this.updatedAt = updatedAt;
      this.inUse = inUse;
   }

   public String getAuthId() {
      return authId;
   }

   /**
    * @return the id of the deleted user
    */
   public String getUserId() {
      return userId;
   }

   public String getEmail() {
      return email;
   }

   public State getState() {
      return state;
   }

   public String getError() {
      return error;
   }

   /**
    * @return the time the user was deleted in milliseconds
    */
   public Long getCreatedAt() {
      return createdAt;
   }

   /**
    * @return the time of the last attempt to delete the identity in milliseconds
    */
   public Long getUpdatedAt() {
      return updatedAt;
   }

   /**
    * @return true when a user holds the identity or the email again, such an identity must not be deleted
    */
   public boolean isInUse() {
      return inUse;
   }
}
