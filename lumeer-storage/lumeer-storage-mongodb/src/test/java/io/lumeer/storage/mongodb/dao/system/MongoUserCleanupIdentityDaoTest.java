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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lumeer.api.model.UserCleanupIdentity;
import io.lumeer.storage.api.exception.StorageException;
import io.lumeer.storage.mongodb.MongoDbTestBase;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

public class MongoUserCleanupIdentityDaoTest extends MongoDbTestBase {

   private static final String USER_ID = "596e3b86d412bc5a3caaa22a";
   private static final String USER_ID2 = "596e3b86d412bc5a3caaa22b";

   private static final String AUTH_ID = "auth0|596e3b86d412bc5a3caaa001";
   private static final String AUTH_ID2 = "google-oauth2|100000000000000000001";
   private static final String AUTH_ID3 = "auth0|596e3b86d412bc5a3caaa003";

   private static final String EMAIL = "user@example.com";
   private static final String EMAIL2 = "user2@example.com";
   private static final String ERROR = "403: insufficient scope";

   private static final ZonedDateTime CREATED_AT = ZonedDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneOffset.UTC);

   private MongoUserCleanupIdentityDao dao;

   @BeforeEach
   public void initDao() {
      dao = new MongoUserCleanupIdentityDao();
      dao.setDatabase(database);

      dao.createRepository();
      assertThat(database.listCollectionNames()).contains(dao.databaseCollectionName());
   }

   @Test
   public void testCreateRepositoryTwice() {
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT));

      dao.createRepository();

      assertThat(dao.getAll()).hasSize(1);
   }

   @Test
   public void testUpsert() {
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT));

      UserCleanupIdentity stored = byAuthId(AUTH_ID);
      assertThat(stored).isNotNull();
      assertThat(stored.getAuthId()).isEqualTo(AUTH_ID);
      assertThat(stored.getUserId()).isEqualTo(USER_ID);
      assertThat(stored.getEmail()).isEqualTo(EMAIL);
      assertThat(stored.getState()).isEqualTo(UserCleanupIdentity.State.PENDING);
      assertThat(stored.getError()).isNull();
      assertThat(stored.getCreatedAt()).isEqualTo(CREATED_AT);
      assertThat(stored.getUpdatedAt()).isEqualTo(CREATED_AT);
   }

   @Test
   public void testUpsertTwiceKeepsLatestPayload() {
      dao.upsert(new UserCleanupIdentity(AUTH_ID, USER_ID, EMAIL, UserCleanupIdentity.State.FAILED, ERROR, CREATED_AT, CREATED_AT));
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT.plusDays(1)));

      assertThat(dao.getAll()).hasSize(1);
      UserCleanupIdentity stored = byAuthId(AUTH_ID);
      assertThat(stored.getState()).isEqualTo(UserCleanupIdentity.State.PENDING);
      assertThat(stored.getError()).isNull();
      assertThat(stored.getCreatedAt()).isEqualTo(CREATED_AT.plusDays(1));
   }

   @Test
   public void testUpsertSameAuthIdForSecondUser() {
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT));
      dao.upsert(pending(AUTH_ID, USER_ID2, EMAIL2, CREATED_AT.plusDays(1)));

      assertThat(dao.getAll()).hasSize(1);
      UserCleanupIdentity stored = byAuthId(AUTH_ID);
      assertThat(stored.getUserId()).isEqualTo(USER_ID2);
      assertThat(stored.getEmail()).isEqualTo(EMAIL2);
      assertThat(stored.getCreatedAt()).isEqualTo(CREATED_AT.plusDays(1));
   }

   @Test
   public void testUpsertWithoutAuthId() {
      assertThatThrownBy(() -> dao.upsert(pending(null, USER_ID, EMAIL, CREATED_AT))).isInstanceOf(StorageException.class);
      assertThatThrownBy(() -> dao.upsert(pending(" ", USER_ID, EMAIL, CREATED_AT))).isInstanceOf(StorageException.class);

      assertThat(dao.getAll()).isEmpty();
   }

   @Test
   public void testMarkFailed() {
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT));
      dao.upsert(pending(AUTH_ID2, USER_ID, EMAIL, CREATED_AT));
      Instant before = Instant.now().minusSeconds(1);

      assertThat(dao.markFailed(AUTH_ID, ERROR)).isTrue();

      UserCleanupIdentity stored = byAuthId(AUTH_ID);
      assertThat(stored.getAuthId()).isEqualTo(AUTH_ID);
      assertThat(stored.getUserId()).isEqualTo(USER_ID);
      assertThat(stored.getEmail()).isEqualTo(EMAIL);
      assertThat(stored.getState()).isEqualTo(UserCleanupIdentity.State.FAILED);
      assertThat(stored.getError()).isEqualTo(ERROR);
      assertThat(stored.getCreatedAt()).isEqualTo(CREATED_AT);
      assertThat(stored.getUpdatedAt().toInstant()).isAfter(before);

      UserCleanupIdentity other = byAuthId(AUTH_ID2);
      assertThat(other.getState()).isEqualTo(UserCleanupIdentity.State.PENDING);
      assertThat(other.getError()).isNull();
   }

   @Test
   public void testMarkFailedNotExisting() {
      assertThat(dao.markFailed(AUTH_ID, ERROR)).isFalse();
      assertThat(dao.markFailed(null, ERROR)).isFalse();
      assertThat(dao.markFailed("", ERROR)).isFalse();

      assertThat(dao.getAll()).isEmpty();
   }

   @Test
   public void testGetAllOldestFirst() {
      dao.upsert(pending(AUTH_ID2, USER_ID, EMAIL, CREATED_AT.plusDays(2)));
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT.plusDays(1)));
      dao.upsert(pending(AUTH_ID3, USER_ID2, EMAIL2, CREATED_AT));

      assertThat(dao.getAll()).extracting(UserCleanupIdentity::getAuthId).containsExactly(AUTH_ID3, AUTH_ID, AUTH_ID2);
   }

   @Test
   public void testPendingAmongAll() {
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT));
      dao.upsert(pending(AUTH_ID2, USER_ID, EMAIL, CREATED_AT.plusDays(1)));
      dao.upsert(pending(AUTH_ID3, USER_ID2, EMAIL2, CREATED_AT.plusDays(2)));
      dao.markFailed(AUTH_ID2, ERROR);

      assertThat(dao.getAll().stream().filter(identity -> identity.getState() == UserCleanupIdentity.State.PENDING))
            .extracting(UserCleanupIdentity::getAuthId).containsExactly(AUTH_ID, AUTH_ID3);
   }

   @Test
   public void testRemove() {
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT));
      dao.upsert(pending(AUTH_ID2, USER_ID, EMAIL, CREATED_AT));
      dao.upsert(pending(AUTH_ID3, USER_ID2, EMAIL2, CREATED_AT));

      assertThat(dao.remove(AUTH_ID2)).isTrue();

      assertThat(dao.getAll()).extracting(UserCleanupIdentity::getAuthId).containsOnly(AUTH_ID, AUTH_ID3);
      assertThat(dao.remove(AUTH_ID2)).isFalse();
      assertThat(dao.remove(null)).isFalse();
      assertThat(dao.getAll()).hasSize(2);
   }

   @Test
   public void testRemoveAll() {
      dao.upsert(pending(AUTH_ID, USER_ID, EMAIL, CREATED_AT));
      dao.upsert(pending(AUTH_ID2, USER_ID, EMAIL, CREATED_AT));
      dao.markFailed(AUTH_ID2, ERROR);

      assertThat(dao.removeAll()).isEqualTo(2);

      assertThat(dao.getAll()).isEmpty();
      assertThat(dao.removeAll()).isZero();
   }

   private UserCleanupIdentity byAuthId(final String authId) {
      return dao.getAll().stream().filter(identity -> identity.getAuthId().equals(authId)).findFirst().orElse(null);
   }

   private UserCleanupIdentity pending(final String authId, final String userId, final String email, final ZonedDateTime time) {
      return new UserCleanupIdentity(authId, userId, email, UserCleanupIdentity.State.PENDING, null, time, time);
   }
}
