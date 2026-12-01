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

import io.lumeer.api.model.UserNotification;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface UserNotificationDao {

   List<UserNotification> getRecentNotifications(final String userId);

   UserNotification getNotificationById(final String notificationId);

   UserNotification updateNotification(final UserNotification notification);

   void updateNotifications(final String searchField, final String searchId, final Map<String, String> updates);

   void removeNotifications(final String searchField, final String searchId, final Set<String> users);

   void deleteNotification(final UserNotification notification);

   /**
    * Deletes the notifications of the user that were created before the given instant, without firing any event.
    *
    * @return the number of deleted notifications.
    */
   long removeUserNotifications(final String userId, final Instant before);

   List<UserNotification> createNotificationsBatch(final List<UserNotification> notifications);

   UserNotification createNotification(final UserNotification notification);

   void createUserNotificationsRepository();
}
