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
 * Outcome of deleting one Auth0 identity.
 */
public final class Auth0RemovalResult {

   public enum Status {
      REMOVED, FAILED, SKIPPED
   }

   private final Status status;
   private final String message;
   private final boolean rateLimited;

   private Auth0RemovalResult(final Status status, final String message, final boolean rateLimited) {
      this.status = status;
      this.message = message;
      this.rateLimited = rateLimited;
   }

   public static Auth0RemovalResult removed() {
      return new Auth0RemovalResult(Status.REMOVED, null, false);
   }

   public static Auth0RemovalResult failed(final String message) {
      return new Auth0RemovalResult(Status.FAILED, message, false);
   }

   public static Auth0RemovalResult rateLimited(final String message) {
      return new Auth0RemovalResult(Status.FAILED, message, true);
   }

   public static Auth0RemovalResult skipped(final String message) {
      return new Auth0RemovalResult(Status.SKIPPED, message, false);
   }

   public Status getStatus() {
      return status;
   }

   /**
    * @return why the identity was not removed, null when it was removed
    */
   public String getMessage() {
      return message;
   }

   /**
    * @return true for a failure caused only by the Auth0 rate limit
    */
   public boolean isRateLimited() {
      return rateLimited;
   }

   @Override
   public String toString() {
      return "Auth0RemovalResult{" +
            "status=" + status +
            ", message='" + message + '\'' +
            ", rateLimited=" + rateLimited +
            '}';
   }
}
