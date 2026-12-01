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
package io.lumeer.storage.api.dao;

import io.lumeer.api.model.User;

import java.util.List;
import java.util.Set;

public interface UserDao {

   User createUser(User user);

   User updateUser(String userId, User user);

   User updateUserTimeZone(final String id, final String timeZone);

   void deleteUser(String userId);

   User getUserByEmail(String email);

   List<User> getUsersByEmails(Set<String> email);

   User getUserByAuthId(String authId);

   User getUserById(String id);

   List<User> getUserByIds(Set<String> ids);

   List<User> getAllUsers(String organizationId);

   List<User> getAllUsers();

   long getReferralsCount(final String referral);

   long getAllUsersCount(String organizationId);

   /**
    * Removes the organization id from every user, in the organizations list as well as in the legacy groups.
    * Only users holding the id are updated, nothing is created.
    */
   void removeOrganization(final String organizationId);

   /**
    * Removes the organization ids from every user and converts the users stored with legacy groups
    * to the organizations list, keeping the organizations these users are read with.
    *
    * @return the number of modified users.
    */
   long removeOrganizationsAndConvertLegacy(final Set<String> organizationIds);

   /**
    * @return ids of all organizations the users are read with, from the organizations lists and the legacy groups.
    */
   Set<String> getReferencedOrganizationIds();

   /**
    * Deletes the user only when it is stored without legacy groups and with no organization.
    *
    * @return true when the user has been deleted.
    */
   boolean deleteUserWithoutOrganizations(final String userId);

   /**
    * @return true when a user holds the authentication id, never for a null or blank id.
    */
   boolean existsUserWithAuthId(final String authId);

   /**
    * @param normalizedEmail
    *       trimmed and lower-cased email.
    * @return true when a user has the email in any letter case, never for a null or blank email.
    */
   boolean existsUserWithEmail(final String normalizedEmail);

   /**
    * @return all authentication ids of the user including the one in the legacy field, empty when there is no such user.
    */
   Set<String> getUserAuthIds(final String userId);
}
