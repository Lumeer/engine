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

package io.lumeer.storage.mongodb.dao.system;

import static org.assertj.core.api.Assertions.assertThat;

import io.lumeer.api.model.NotificationType;
import io.lumeer.api.model.UserNotification;
import io.lumeer.engine.api.data.DataDocument;
import io.lumeer.storage.mongodb.MongoDbTestBase;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;

public class MongoUserNotificationDaoTest extends MongoDbTestBase {

   private static final String USER_ID = "596e3b86d412bc5a3caaa22a";
   private static final String USER_ID2 = "596e3b86d412bc5a3caaa22b";

   private static final ZonedDateTime BOUND = ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneOffset.UTC);

   private MongoUserNotificationDao mongoUserNotificationDao;

   @BeforeEach
   public void initUserNotificationDao() {
      mongoUserNotificationDao = new MongoUserNotificationDao();
      mongoUserNotificationDao.setDatabase(database);

      mongoUserNotificationDao.createUserNotificationsRepository();
      assertThat(database.listCollectionNames()).contains(MongoUserNotificationDao.COLLECTION_NAME);
   }

   @Test
   public void testRemoveUserNotifications() {
      createNotification(USER_ID, BOUND.minusYears(1));
      createNotification(USER_ID, BOUND.minusSeconds(1));
      UserNotification other = createNotification(USER_ID2, BOUND.minusYears(1));

      long removed = mongoUserNotificationDao.removeUserNotifications(USER_ID, BOUND.toInstant());

      assertThat(removed).isEqualTo(2);
      assertThat(mongoUserNotificationDao.getRecentNotifications(USER_ID)).isEmpty();
      assertThat(mongoUserNotificationDao.getRecentNotifications(USER_ID2)).extracting(UserNotification::getId).containsOnly(other.getId());
   }

   @Test
   public void testRemoveUserNotificationsKeepsNewerOnes() {
      createNotification(USER_ID, BOUND.minusDays(1));
      UserNotification atBound = createNotification(USER_ID, BOUND);
      UserNotification newer = createNotification(USER_ID, BOUND.plusSeconds(1));

      long removed = mongoUserNotificationDao.removeUserNotifications(USER_ID, BOUND.toInstant());

      assertThat(removed).isEqualTo(1);
      assertThat(mongoUserNotificationDao.getRecentNotifications(USER_ID)).extracting(UserNotification::getId).containsOnly(atBound.getId(), newer.getId());
   }

   private UserNotification createNotification(final String userId, final ZonedDateTime createdAt) {
      return mongoUserNotificationDao.createNotification(new UserNotification(userId, createdAt, false, null, NotificationType.ORGANIZATION_SHARED, new DataDocument()));
   }
}
