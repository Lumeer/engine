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

import io.lumeer.api.SelectedWorkspace;
import io.lumeer.api.model.AdminJob;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.OrganizationLoginsInfo;
import io.lumeer.api.model.Project;
import io.lumeer.api.model.User;
import io.lumeer.api.model.UserNotification;
import io.lumeer.core.WorkspaceContext;
import io.lumeer.core.adapter.FileAttachmentAdapter;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.core.util.LumeerS3Client;
import io.lumeer.engine.annotation.SystemDataStorage;
import io.lumeer.engine.api.data.DataStorage;
import io.lumeer.storage.api.DataStorageFactory;
import io.lumeer.storage.api.StorageCleaner;
import io.lumeer.storage.api.StorageCleaner.Orphan;
import io.lumeer.storage.api.dao.context.DaoContextSnapshot;

import java.time.ZonedDateTime;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jakarta.enterprise.concurrent.ManagedExecutorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Runs the long administration jobs in background, so that they do not depend on the request that started them.
 * Nothing is announced to users, the jobs work only with what is not in use anymore.
 */
@ApplicationScoped
public class AdminJobRunner extends WorkspaceContext {

   /** orphans removed at the same time */
   static final int WORKERS = 4;

   /** the least time between two saves of the progress */
   static final long SAVE_INTERVAL_MILLIS = 2000L;

   private static final SelectedWorkspace NO_WORKSPACE = new SelectedWorkspace() {
      @Override
      public Optional<Organization> getOrganization() {
         return Optional.empty();
      }

      @Override
      public Optional<Project> getProject() {
         return Optional.empty();
      }
   };

   private static final Logger log = Logger.getLogger(AdminJobRunner.class.getName());

   @Inject
   private ManagedExecutorService executorService;

   @Inject
   private AdminJobStore jobStore;

   @Inject
   @SystemDataStorage
   private DataStorage systemStorage;

   @Inject
   private DataStorageFactory storageFactory;

   private final AtomicBoolean running = new AtomicBoolean(false);

   /**
    * @return true when any administration job is running, on this server or on another one
    */
   public boolean isAnyJobRunning() {
      return running.get()
            || jobStore.get(AdminJob.ORGANIZATIONS_CLEANUP).getState() == AdminJob.State.RUNNING
            || jobStore.get(AdminJob.ORPHANS).getState() == AdminJob.State.RUNNING;
   }

   /**
    * Deletes the organizations where nobody logged in for the given number of months together with everything they left behind.
    *
    * @return the started job, or null when another job is running
    */
   public AdminJob startOrganizationsCleanup(final int months) {
      final AdminJob job = newJob(AdminJob.ORGANIZATIONS_CLEANUP, false, AdminJob.Phase.FINDING_ORGANIZATIONS);
      return start(job, () -> cleanOrganizations(job, months));
   }

   /**
    * Finds what deleted organizations, projects, tables and link types left behind and optionally removes it.
    *
    * @param remove
    *       false to only count the orphans
    * @return the started job, or null when another job is running
    */
   public AdminJob startOrphans(final boolean remove) {
      final AdminJob job = newJob(AdminJob.ORPHANS, !remove, AdminJob.Phase.FINDING_ORPHANS);
      return start(job, () -> processOrphans(job, remove));
   }

   private AdminJob newJob(final String name, final boolean dryRun, final AdminJob.Phase phase) {
      final AdminJob job = new AdminJob(name);
      job.setState(AdminJob.State.RUNNING);
      job.setDryRun(dryRun);
      job.setPhase(phase);
      job.setStartedAt(System.currentTimeMillis());
      return job;
   }

   private synchronized AdminJob start(final AdminJob job, final Runnable work) {
      if (isAnyJobRunning() || !running.compareAndSet(false, true)) {
         return null;
      }
      try {
         jobStore.save(job);
         executorService.submit(() -> run(job, work));
      } catch (RuntimeException e) {
         running.set(false);
         job.setState(AdminJob.State.FAILED);
         job.setMessage(String.valueOf(e.getMessage()));
         job.setFinishedAt(System.currentTimeMillis());
         try {
            jobStore.save(job);
         } catch (RuntimeException ignored) {
            // the start has failed already, that is what gets reported
         }
         throw e;
      }
      return job;
   }

   private void run(final AdminJob job, final Runnable work) {
      try {
         log.info("Administration job " + job.getName() + " started.");
         work.run();
         job.setState(AdminJob.State.FINISHED);
      } catch (Throwable e) {
         // errors as well, the job must never stay running
         log.log(Level.SEVERE, "Administration job " + job.getName() + " failed.", e);
         job.setState(AdminJob.State.FAILED);
         job.setMessage(String.valueOf(e.getMessage()));
      } finally {
         running.set(false);
         job.setFinishedAt(System.currentTimeMillis());
         try {
            jobStore.save(job);
         } catch (Exception e) {
            log.log(Level.SEVERE, "Unable to store the result of the administration job " + job.getName() + ".", e);
         }
         log.info(String.format("Administration job %s ended as %s: organizations %d/%d, orphans %d/%d, failed %d.", job.getName(), job.getState(),
               job.getOrganizationsDeleted(), job.getOrganizations(), job.getOrphansRemoved(), job.getOrphans(), job.getFailed()));
      }
   }

   private void cleanOrganizations(final AdminJob job, final int months) {
      // organizations without their own database configuration share one storage, the id does not matter
      final DataStorage userStorage = getDataStorage("");
      final DaoContextSnapshot systemDao = storageFactory.getDaoContextSnapshot(systemStorage, userStorage, NO_WORKSPACE);

      final List<Organization> inactive = findInactiveOrganizations(systemDao, userStorage, months);
      job.setOrganizations(inactive.size());
      job.setPhase(AdminJob.Phase.DELETING_ORGANIZATIONS);
      jobStore.save(job);

      // only what names the organization is removed here, its storage becomes orphaned and goes in the next phase
      long lastSave = System.currentTimeMillis();
      for (final Organization organization : inactive) {
         try {
            systemDao.getDelayedActionDao().deleteAllScheduledActions(organization.getId());
            systemDao.getUserNotificationDao().removeNotifications(UserNotification.DATA + "." + UserNotification.OrganizationShared.ORGANIZATION_ID, organization.getId(), Set.of());
            systemDao.getOrganizationDao().deleteOrganization(organization.getId());
            job.setOrganizationsDeleted(job.getOrganizationsDeleted() + 1);
         } catch (Exception e) {
            log.log(Level.WARNING, "Unable to delete organization " + organization.getCode() + " (" + organization.getId() + ").", e);
            job.setFailed(job.getFailed() + 1);
         }
         if (System.currentTimeMillis() - lastSave > SAVE_INTERVAL_MILLIS) {
            jobStore.save(job);
            lastSave = System.currentTimeMillis();
         }
      }

      job.setPhase(AdminJob.Phase.FINDING_ORPHANS);
      jobStore.save(job);
      processOrphans(job, userStorage, true);
   }

   private List<Organization> findInactiveOrganizations(final DaoContextSnapshot systemDao, final DataStorage userStorage, final int months) {
      final List<String> whitelistedDomains = configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_DOMAINS);
      final List<String> whitelistedEmails = configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_EMAILS);

      final Map<String, User> usersById = systemDao.getUserDao().getAllUsers().stream().collect(Collectors.toMap(User::getId, user -> user, (first, second) -> first));
      final Map<String, ZonedDateTime> usersLastLogins = systemDao.getUserLoginDao().getUsersLastLogins();

      final Set<String> systemOrganizations = InactiveOrganizations.systemOrganizations(configurationProducer);
      final Date now = new Date();

      return systemDao.getOrganizationDao().getAllOrganizations().stream().filter(organization -> {
         if (systemOrganizations.contains(organization.getId())) {
            return false;
         }
         final DaoContextSnapshot organizationDao = storageFactory.getDaoContextSnapshot(systemStorage, userStorage, new Workspace(organization, null));
         // the codes of projects are only shown in the list, they do not decide anything
         final OrganizationLoginsInfo info = InactiveOrganizations.loginsInfo(organization, usersById, usersLastLogins,
               () -> organizationDao.getGroupDao().getAllGroups(organization.getId()), Set.of());
         return InactiveOrganizations.isInactive(info, months, whitelistedDomains, whitelistedEmails)
               // asked last, it reads the payments of the organization
               && !InactiveOrganizations.hasValidLicense(organizationDao.getPaymentDao().getPayments(organization.getId()), now);
      }).collect(Collectors.toList());
   }

   private void processOrphans(final AdminJob job, final boolean remove) {
      processOrphans(job, getDataStorage(""), remove);
   }

   private void processOrphans(final AdminJob job, final DataStorage userStorage, final boolean remove) {
      final StorageCleaner cleaner = storageFactory.getStorageCleaner(systemStorage, userStorage);
      final List<Orphan> orphans = cleaner.findOrphans();

      final Map<String, Integer> kinds = new LinkedHashMap<>();
      for (final StorageCleaner.OrphanKind kind : StorageCleaner.OrphanKind.values()) {
         kinds.put(kind.name(), 0);
      }
      orphans.forEach(orphan -> kinds.merge(orphan.kind().name(), (int) orphan.count(), Integer::sum));
      job.setOrphanKinds(kinds);
      job.setOrphans(kinds.values().stream().mapToInt(Integer::intValue).sum());
      if (!remove) {
         return;
      }

      job.setPhase(AdminJob.Phase.REMOVING_ORPHANS);
      jobStore.save(job);
      final DaoContextSnapshot systemDao = storageFactory.getDaoContextSnapshot(systemStorage, userStorage, NO_WORKSPACE);
      final FileAttachmentAdapter files = new FileAttachmentAdapter(new LumeerS3Client(configurationProducer), systemDao.getFileAttachmentDao(), configurationProducer.getEnvironment().name());
      removeOrphans(job, cleaner, files, orphans);
   }

   private void removeOrphans(final AdminJob job, final StorageCleaner cleaner, final FileAttachmentAdapter files, final List<Orphan> orphans) {
      final Queue<Orphan> queue = new ConcurrentLinkedQueue<>(orphans);
      final AtomicInteger removed = new AtomicInteger(job.getOrphansRemoved());
      final AtomicInteger failed = new AtomicInteger(job.getFailed());
      final Object saveLock = new Object();
      final long[] lastSave = { System.currentTimeMillis() };

      final Runnable worker = () -> {
         Orphan orphan;
         while ((orphan = queue.poll()) != null) {
            try {
               if (orphan.kind() == StorageCleaner.OrphanKind.FILE_ATTACHMENTS) {
                  // the files go first, their records are the only way to find them
                  final String[] workspace = orphan.ownerId().split("/");
                  if (!files.removeAllFiles(files.getProjectLocation(workspace[0], workspace[1]))) {
                     throw new IllegalStateException("Some files could not be removed, their records are kept.");
                  }
               }
               cleaner.drop(orphan);
               removed.addAndGet((int) orphan.count());
            } catch (Exception e) {
               log.log(Level.WARNING, "Unable to remove orphaned " + orphan.name() + " of " + orphan.ownerId() + ".", e);
               failed.incrementAndGet();
            }
            synchronized (saveLock) {
               if (System.currentTimeMillis() - lastSave[0] > SAVE_INTERVAL_MILLIS) {
                  job.setOrphansRemoved(removed.get());
                  job.setFailed(failed.get());
                  try {
                     jobStore.save(job);
                  } catch (Exception e) {
                     log.log(Level.WARNING, "Unable to store the progress of the administration job " + job.getName() + ".", e);
                  }
                  lastSave[0] = System.currentTimeMillis();
               }
            }
         }
      };

      // this thread is one of the workers
      final int helpers = Math.min(WORKERS, orphans.size()) - 1;
      final CountDownLatch done = new CountDownLatch(Math.max(helpers, 0));
      for (int i = 0; i < helpers; i++) {
         executorService.submit(() -> {
            try {
               worker.run();
            } finally {
               done.countDown();
            }
         });
      }
      worker.run();
      try {
         done.await();
      } catch (InterruptedException e) {
         Thread.currentThread().interrupt();
         throw new IllegalStateException("The removal of orphans was interrupted.", e);
      } finally {
         job.setOrphansRemoved(removed.get());
         job.setFailed(failed.get());
      }
   }
}
