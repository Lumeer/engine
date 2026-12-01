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

import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Map;

public interface UserLoginDao {

   void userLoggedIn(final String userId);

   void createLoginRepository();

   ZonedDateTime getPreviousLoginDate(final String userId);

   Map<String, ZonedDateTime> getUsersLastLogins();

   /**
    * Deletes the login records of the user that are older than the given instant.
    *
    * @return the number of deleted records.
    */
   long deleteUserLogins(final String userId, final Instant before);

}
