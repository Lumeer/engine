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

import io.lumeer.api.model.AdminJob;
import io.lumeer.engine.annotation.SystemDataStorage;
import io.lumeer.engine.api.data.DataDocument;
import io.lumeer.engine.api.data.DataStorage;
import io.lumeer.engine.api.data.DataStorageDialect;

import java.util.LinkedHashMap;
import java.util.Map;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Keeps the state of administration jobs in the system database, so that every server of a cluster
 * reports the same state and the result of a job survives a restart.
 */
@ApplicationScoped
public class AdminJobStore {

   static final String COLLECTION = "adminJobs";

   /** a running job which did not report for this long is considered interrupted */
   static final long STALE_MILLIS = 30 * 60 * 1000L;

   private static final String NAME = "name";
   private static final String STATE = "state";
   private static final String PHASE = "phase";
   private static final String DRY_RUN = "dryRun";
   private static final String ORGANIZATIONS = "organizations";
   private static final String ORGANIZATIONS_DELETED = "organizationsDeleted";
   private static final String ORPHANS = "orphans";
   private static final String ORPHANS_REMOVED = "orphansRemoved";
   private static final String FAILED = "failed";
   private static final String USERS_UPDATED = "usersUpdated";
   private static final String USER_CANDIDATES = "userCandidates";
   private static final String USERS_DELETED = "usersDeleted";
   private static final String USERS_SKIPPED = "usersSkipped";
   private static final String USERS_RETURNED = "usersReturned";
   private static final String IDENTITIES_REMOVED = "identitiesRemoved";
   private static final String IDENTITIES_FAILED = "identitiesFailed";
   private static final String IDENTITIES_SKIPPED = "identitiesSkipped";
   private static final String USERS_WITHOUT_IDENTITY = "usersWithoutIdentity";
   private static final String ORPHAN_KINDS = "orphanKinds";
   private static final String STARTED_AT = "startedAt";
   private static final String UPDATED_AT = "updatedAt";
   private static final String FINISHED_AT = "finishedAt";
   private static final String MESSAGE = "message";

   @Inject
   @SystemDataStorage
   private DataStorage systemDataStorage;

   @Inject
   private DataStorageDialect dataStorageDialect;

   public AdminJob get(final String name) {
      final DataDocument document = systemDataStorage.readDocument(COLLECTION, dataStorageDialect.fieldValueFilter(NAME, name));
      final AdminJob job = document != null ? fromDocument(document) : new AdminJob(name);
      if (isStale(job, System.currentTimeMillis())) {
         job.setState(AdminJob.State.INTERRUPTED);
      }
      return job;
   }

   public void save(final AdminJob job) {
      job.setUpdatedAt(System.currentTimeMillis());
      systemDataStorage.replaceDocument(COLLECTION, toDocument(job), dataStorageDialect.fieldValueFilter(NAME, job.getName()));
   }

   static boolean isStale(final AdminJob job, final long now) {
      return job.getState() == AdminJob.State.RUNNING && (job.getUpdatedAt() == null || now - job.getUpdatedAt() > STALE_MILLIS);
   }

   static DataDocument toDocument(final AdminJob job) {
      return new DataDocument()
            .append(NAME, job.getName())
            .append(STATE, job.getState().name())
            .append(PHASE, job.getPhase() != null ? job.getPhase().name() : null)
            .append(DRY_RUN, job.isDryRun())
            .append(ORGANIZATIONS, job.getOrganizations())
            .append(ORGANIZATIONS_DELETED, job.getOrganizationsDeleted())
            .append(ORPHANS, job.getOrphans())
            .append(ORPHANS_REMOVED, job.getOrphansRemoved())
            .append(FAILED, job.getFailed())
            .append(USERS_UPDATED, job.getUsersUpdated())
            .append(USER_CANDIDATES, job.getUserCandidates())
            .append(USERS_DELETED, job.getUsersDeleted())
            .append(USERS_SKIPPED, job.getUsersSkipped())
            .append(USERS_RETURNED, job.getUsersReturned())
            .append(IDENTITIES_REMOVED, job.getIdentitiesRemoved())
            .append(IDENTITIES_FAILED, job.getIdentitiesFailed())
            .append(IDENTITIES_SKIPPED, job.getIdentitiesSkipped())
            .append(USERS_WITHOUT_IDENTITY, job.getUsersWithoutIdentity())
            .append(ORPHAN_KINDS, new DataDocument(new LinkedHashMap<>(job.getOrphanKinds())))
            .append(STARTED_AT, job.getStartedAt())
            .append(UPDATED_AT, job.getUpdatedAt())
            .append(FINISHED_AT, job.getFinishedAt())
            .append(MESSAGE, job.getMessage());
   }

   static AdminJob fromDocument(final DataDocument document) {
      final AdminJob job = new AdminJob(document.getString(NAME));
      job.setState(AdminJob.State.valueOf(document.getString(STATE, AdminJob.State.NONE.name())));
      final String phase = document.getString(PHASE);
      job.setPhase(phase != null ? AdminJob.Phase.valueOf(phase) : null);
      job.setDryRun(document.getBoolean(DRY_RUN, false));
      job.setOrganizations(document.getInteger(ORGANIZATIONS, 0));
      job.setOrganizationsDeleted(document.getInteger(ORGANIZATIONS_DELETED, 0));
      job.setOrphans(document.getInteger(ORPHANS, 0));
      job.setOrphansRemoved(document.getInteger(ORPHANS_REMOVED, 0));
      job.setFailed(document.getInteger(FAILED, 0));
      job.setUsersUpdated(document.getInteger(USERS_UPDATED, 0));
      job.setUserCandidates(document.getInteger(USER_CANDIDATES, 0));
      job.setUsersDeleted(document.getInteger(USERS_DELETED, 0));
      job.setUsersSkipped(document.getInteger(USERS_SKIPPED, 0));
      job.setUsersReturned(document.getInteger(USERS_RETURNED, 0));
      job.setIdentitiesRemoved(document.getInteger(IDENTITIES_REMOVED, 0));
      job.setIdentitiesFailed(document.getInteger(IDENTITIES_FAILED, 0));
      job.setIdentitiesSkipped(document.getInteger(IDENTITIES_SKIPPED, 0));
      job.setUsersWithoutIdentity(document.getInteger(USERS_WITHOUT_IDENTITY, 0));
      final Map<String, Integer> orphanKinds = new LinkedHashMap<>();
      final Object kinds = document.get(ORPHAN_KINDS);
      if (kinds instanceof Map<?, ?> map) {
         map.forEach((kind, count) -> {
            if (count instanceof Number number) {
               orphanKinds.put(String.valueOf(kind), number.intValue());
            }
         });
      }
      job.setOrphanKinds(orphanKinds);
      job.setStartedAt(document.getLong(STARTED_AT));
      job.setUpdatedAt(document.getLong(UPDATED_AT));
      job.setFinishedAt(document.getLong(FINISHED_AT));
      job.setMessage(document.getString(MESSAGE));
      return job;
   }
}
