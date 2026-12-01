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

import java.util.List;
import java.util.Map;

/**
 * What the user cleanup would do with the given protection period. Nothing is changed by asking for it.
 */
public class UserCleanupPreview {

   /**
    * A user who would be deleted.
    */
   public static class Candidate {

      private final String id;
      private final String email;
      private final Long lastLogin;
      private final Long createdAt;

      public Candidate(final String id, final String email, final Long lastLogin, final Long createdAt) {
         this.id = id;
         this.email = email;
         this.lastLogin = lastLogin;
         this.createdAt = createdAt;
      }

      public String getId() {
         return id;
      }

      public String getEmail() {
         return email;
      }

      /**
       * @return the time of the most recent login in milliseconds, null when the user never logged in
       */
      public Long getLastLogin() {
         return lastLogin;
      }

      /**
       * @return the time the account was created in milliseconds, null when it is not known
       */
      public Long getCreatedAt() {
         return createdAt;
      }
   }

   private final int months;
   private final int usersCount;
   private final int membersCount;
   private final int withoutOrganizationCount;
   private final int protectedCount;
   private final Map<String, Integer> protectedCounts;
   private final int candidatesCount;
   private final List<Candidate> candidates;

   public UserCleanupPreview(final int months, final int usersCount, final int membersCount, final int withoutOrganizationCount,
         final int protectedCount, final Map<String, Integer> protectedCounts, final List<Candidate> candidates) {
      this.months = months;
      this.usersCount = usersCount;
      this.membersCount = membersCount;
      this.withoutOrganizationCount = withoutOrganizationCount;
      this.protectedCount = protectedCount;
      this.protectedCounts = protectedCounts;
      this.candidatesCount = candidates.size();
      this.candidates = candidates;
   }

   /**
    * @return the protection period that was really used, the requested one is raised to the shortest allowed
    */
   public int getMonths() {
      return months;
   }

   public int getUsersCount() {
      return usersCount;
   }

   /**
    * @return the number of users who belong to an existing organization
    */
   public int getMembersCount() {
      return membersCount;
   }

   /**
    * @return the number of users who belong to no existing organization, both the protected ones and the candidates
    */
   public int getWithoutOrganizationCount() {
      return withoutOrganizationCount;
   }

   public int getProtectedCount() {
      return protectedCount;
   }

   /**
    * @return the number of protected users by the reason they are kept for, with a zero for the reasons nobody has
    */
   public Map<String, Integer> getProtectedCounts() {
      return protectedCounts;
   }

   public int getCandidatesCount() {
      return candidatesCount;
   }

   public List<Candidate> getCandidates() {
      return candidates;
   }
}
