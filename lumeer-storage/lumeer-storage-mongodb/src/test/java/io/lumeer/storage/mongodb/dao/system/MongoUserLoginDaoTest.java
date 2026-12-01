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

import io.lumeer.api.model.UserLoginEvent;
import io.lumeer.storage.mongodb.MongoDbTestBase;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

public class MongoUserLoginDaoTest extends MongoDbTestBase {

   private static final String USER_ID = "596e3b86d412bc5a3caaa22a";
   private static final String USER_ID2 = "596e3b86d412bc5a3caaa22b";

   private static final ZonedDateTime BOUND = ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneOffset.UTC);

   private MongoUserLoginDao mongoUserLoginDao;

   @BeforeEach
   public void initUserLoginDao() {
      mongoUserLoginDao = new MongoUserLoginDao();
      mongoUserLoginDao.setDatabase(database);

      mongoUserLoginDao.createLoginRepository();
      assertThat(database.listCollectionNames()).contains(mongoUserLoginDao.databaseCollectionName());
   }

   @Test
   public void testDeleteUserLogins() {
      createLogin(USER_ID, BOUND.minusYears(2));
      createLogin(USER_ID, BOUND.minusSeconds(1));
      createLogin(USER_ID2, BOUND.minusYears(2));

      long deleted = mongoUserLoginDao.deleteUserLogins(USER_ID, BOUND.toInstant());

      assertThat(deleted).isEqualTo(2);
      assertThat(storedLogins()).extracting(UserLoginEvent::getUserId).containsOnly(USER_ID2);
   }

   @Test
   public void testDeleteUserLoginsKeepsNewerRecords() {
      createLogin(USER_ID, BOUND.minusDays(1));
      createLogin(USER_ID, BOUND);
      createLogin(USER_ID, BOUND.plusSeconds(1));

      long deleted = mongoUserLoginDao.deleteUserLogins(USER_ID, BOUND.toInstant());

      assertThat(deleted).isEqualTo(1);
      assertThat(storedLogins()).extracting(login -> login.getDate().toInstant())
                                .containsOnly(BOUND.toInstant(), BOUND.plusSeconds(1).toInstant());
      assertThat(mongoUserLoginDao.getUsersLastLogins().get(USER_ID).toInstant()).isEqualTo(BOUND.plusSeconds(1).toInstant());
   }

   @Test
   public void testDeleteUserLoginsWithoutRecords() {
      createLogin(USER_ID2, BOUND.minusDays(1));

      assertThat(mongoUserLoginDao.deleteUserLogins(USER_ID, Instant.now())).isZero();
      assertThat(storedLogins()).hasSize(1);
   }

   private void createLogin(final String userId, final ZonedDateTime date) {
      mongoUserLoginDao.databaseCollection().insertOne(new UserLoginEvent(null, userId, date));
   }

   private List<UserLoginEvent> storedLogins() {
      return mongoUserLoginDao.databaseCollection().find().into(new ArrayList<>());
   }
}
