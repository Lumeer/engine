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
package io.lumeer.core.admin;

import static org.assertj.core.api.Assertions.assertThat;

import io.lumeer.api.model.AdminJob;
import io.lumeer.engine.api.data.DataDocument;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;

public class AdminJobStoreTest {

   @Test
   public void keepsEverythingWhenStored() {
      final AdminJob job = new AdminJob(AdminJob.ORGANIZATIONS_CLEANUP);
      job.setState(AdminJob.State.RUNNING);
      job.setPhase(AdminJob.Phase.REMOVING_ORPHANS);
      job.setDryRun(true);
      job.setOrganizations(5000);
      job.setOrganizationsDeleted(4999);
      job.setOrphans(120000);
      job.setOrphansRemoved(300);
      job.setFailed(1);
      job.setUsersUpdated(11);
      job.setUserCandidates(12);
      job.setUsersDeleted(13);
      job.setUsersSkipped(14);
      job.setUsersReturned(15);
      job.setIdentitiesRemoved(16);
      job.setIdentitiesFailed(17);
      job.setIdentitiesSkipped(18);
      job.setUsersWithoutIdentity(19);
      job.setOrphanKinds(Map.of("TABLE_DATA", 100000, "PROJECT", 20000));
      job.setStartedAt(1000L);
      job.setUpdatedAt(2000L);
      job.setFinishedAt(3000L);
      job.setMessage("message");

      final AdminJob stored = AdminJobStore.fromDocument(AdminJobStore.toDocument(job));

      assertThat(stored).usingRecursiveComparison().isEqualTo(job);
   }

   @Test
   public void keepsEveryNumberWhenStored() throws Exception {
      final AdminJob job = new AdminJob(AdminJob.USERS_CLEANUP);
      job.setState(AdminJob.State.RUNNING);
      job.setPhase(AdminJob.Phase.DELETING_USERS);
      // every counter gets its own value, so that a counter that is not stored or is stored under another name is found
      int value = 100;
      for (final Field field : AdminJob.class.getDeclaredFields()) {
         if (field.getType() == int.class) {
            field.setAccessible(true);
            field.setInt(job, value++);
         }
      }

      final AdminJob stored = AdminJobStore.fromDocument(AdminJobStore.toDocument(job));

      assertThat(value).isGreaterThan(100 + 9);
      assertThat(stored).usingRecursiveComparison().isEqualTo(job);
   }

   @Test
   public void readsAJobStoredBeforeTheUserCleanup() {
      final DataDocument document = AdminJobStore.toDocument(new AdminJob(AdminJob.ORPHANS));
      document.remove("usersDeleted");
      document.remove("identitiesFailed");

      final AdminJob stored = AdminJobStore.fromDocument(document);

      assertThat(stored.getUsersDeleted()).isZero();
      assertThat(stored.getIdentitiesFailed()).isZero();
   }

   @Test
   public void readsAJobThatJustStarted() {
      final AdminJob job = new AdminJob(AdminJob.ORPHANS);
      job.setState(AdminJob.State.RUNNING);

      final AdminJob stored = AdminJobStore.fromDocument(AdminJobStore.toDocument(job));

      assertThat(stored).usingRecursiveComparison().isEqualTo(job);
      assertThat(stored.getPhase()).isNull();
      assertThat(stored.getFinishedAt()).isNull();
      assertThat(stored.getOrphanKinds()).isEmpty();
   }

   @Test
   public void readsNumbersStoredInAnotherWidth() {
      final DataDocument document = AdminJobStore.toDocument(new AdminJob(AdminJob.ORPHANS));
      document.put("orphanKinds", new DataDocument("PROJECT", 7L));

      assertThat(AdminJobStore.fromDocument(document).getOrphanKinds()).containsEntry("PROJECT", 7);
   }

   @Test
   public void runningJobWithoutNewsIsStale() {
      final long now = 100 * AdminJobStore.STALE_MILLIS;
      final AdminJob job = new AdminJob(AdminJob.ORPHANS);
      job.setState(AdminJob.State.RUNNING);

      job.setUpdatedAt(now - 1000);
      assertThat(AdminJobStore.isStale(job, now)).isFalse();

      job.setUpdatedAt(now - AdminJobStore.STALE_MILLIS - 1);
      assertThat(AdminJobStore.isStale(job, now)).isTrue();

      job.setUpdatedAt(null);
      assertThat(AdminJobStore.isStale(job, now)).isTrue();

      job.setState(AdminJob.State.FINISHED);
      job.setUpdatedAt(0L);
      assertThat(AdminJobStore.isStale(job, now)).isFalse();
   }
}
