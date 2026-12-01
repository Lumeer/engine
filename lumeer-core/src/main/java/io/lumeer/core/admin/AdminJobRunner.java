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
import io.lumeer.api.model.Group;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.OrganizationLoginsInfo;
import io.lumeer.api.model.Project;
import io.lumeer.api.model.User;
import io.lumeer.api.model.UserNotification;
import io.lumeer.core.WorkspaceContext;
import io.lumeer.core.adapter.FileAttachmentAdapter;
import io.lumeer.core.auth.Auth0IdentityRemover;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.core.util.LumeerS3Client;
import io.lumeer.engine.annotation.SystemDataStorage;
import io.lumeer.engine.api.data.DataStorage;
import io.lumeer.storage.api.DataStorageFactory;
import io.lumeer.storage.api.StorageCleaner;
import io.lumeer.storage.api.StorageCleaner.Orphan;
import io.lumeer.storage.api.dao.GroupDao;
import io.lumeer.storage.api.dao.context.DaoContextSnapshot;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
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
            || jobStore.get(AdminJob.ORPHANS).getState() == AdminJob.State.RUNNING
            || jobStore.get(AdminJob.USERS_CLEANUP).getState() == AdminJob.State.RUNNING;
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

   /**
    * Deletes the users who belong to no organization and did not log in for the given number of months, from the database
    * and then from Auth0, see {@link UserCleanup}.
    *
    * @param identityRemover
    *       deletes the Auth0 identities, created for this run on the thread of the request
    * @param startedByUserId
    *       id of the administrator who starts the job, for the log
    * @return the started job, or null when another job is running
    */
   public AdminJob startUsersCleanup(final int months, final Auth0IdentityRemover identityRemover, final String startedByUserId) {
      final AdminJob job = newJob(AdminJob.USERS_CLEANUP, false, AdminJob.Phase.REMOVING_MISSING_ORGANIZATIONS);
      return start(job, () -> cleanUsers(job, months, identityRemover, startedByUserId));
   }

   /**
    * @return the protection period and the emails that are never deleted, as the user cleanup uses them
    */
   public UserCleanupSelection.Rules getUsersCleanupRules(final int months) {
      return UserCleanupSelection.Rules.of(months,
            configurationProducer.getArray(DefaultConfigurationProducer.ADMIN_USER_EMAILS),
            configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_EMAILS),
            configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_DOMAINS));
   }

   /**
    * Reads what the users are selected from for the user cleanup, the preview and the job read it the same way.
    * Pass the result to {@link UserCleanup#select(UserCleanup.Inputs, UserCleanupSelection.Rules, ZonedDateTime)}.
    */
   public UserCleanup.Inputs collectUsersCleanupInputs() {
      return collectUsersCleanupInputs(storageFactory.getDaoContextSnapshot(systemStorage, getDataStorage(""), NO_WORKSPACE));
   }

   private UserCleanup.Inputs collectUsersCleanupInputs(final DaoContextSnapshot systemDao) {
      // the teams are in the storage of their organization
      return collectUsersCleanupInputs(systemDao, organization ->
            storageFactory.getDaoContextSnapshot(systemStorage, getDataStorage(organization.getId()), new Workspace(organization, null)).getGroupDao());
   }

   /**
    * @param groupDaos
    *       gives the access to the teams of an organization
    */
   static UserCleanup.Inputs collectUsersCleanupInputs(final DaoContextSnapshot systemDao, final Function<Organization, GroupDao> groupDaos) {
      final List<User> users = systemDao.getUserDao().getAllUsers();
      final Map<String, ZonedDateTime> lastLogins = systemDao.getUserLoginDao().getUsersLastLogins();

      final Set<String> organizationIds = new HashSet<>();
      final Set<String> memberUserIds = new HashSet<>();
      boolean dataComplete = true;
      for (final Organization organization : systemDao.getOrganizationDao().getAllOrganizations()) {
         organizationIds.add(organization.getId());
         try {
            final Set<String> userIds = UserCleanup.organizationUserIds(organization);
            if (userIds == null) {
               throw new IllegalStateException("The organization has no permissions.");
            }
            memberUserIds.addAll(userIds);

            // every team counts, whatever it is allowed to do
            for (final Group group : groupDaos.apply(organization).getAllGroups(organization.getId())) {
               if (group.getUsers() != null) {
                  group.getUsers().stream().filter(Objects::nonNull).forEach(memberUserIds::add);
               }
            }
         } catch (Exception e) {
            // nobody is deleted then, a member of this organization cannot be told from a user without an organization
            log.log(Level.WARNING, "Unable to read the members of organization " + organization.getId() + ", no user will be selected for deletion.", e);
            dataComplete = false;
         }
      }
      return new UserCleanup.Inputs(users, organizationIds, memberUserIds, dataComplete, lastLogins);
   }

   private void cleanUsers(final AdminJob job, final int months, final Auth0IdentityRemover identityRemover, final String startedByUserId) {
      final UserCleanupSelection.Rules rules = getUsersCleanupRules(months);
      log.info("User cleanup started by user " + startedByUserId + " for users away longer than " + rules.getMonths() + " months (" + months + " requested).");

      final DaoContextSnapshot systemDao = storageFactory.getDaoContextSnapshot(systemStorage, getDataStorage(""), NO_WORKSPACE);
      new UserCleanup(systemDao.getUserDao(), systemDao.getUserLoginDao(), systemDao.getUserNotificationDao(), systemDao.getUserCleanupIdentityDao(),
            systemDao.getOrganizationDao(), identityRemover, () -> collectUsersCleanupInputs(systemDao), rules, Clock.systemUTC(), jobStore::save).run(job);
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
         log.info(String.format("Administration job %s ended as %s: organizations %d/%d, orphans %d/%d, failed %d, "
                     + "users changed %d, users deleted %d/%d (skipped %d, returned %d, without identity %d), identities removed or absent %d, failed %d, skipped %d.",
               job.getName(), job.getState(), job.getOrganizationsDeleted(), job.getOrganizations(), job.getOrphansRemoved(), job.getOrphans(), job.getFailed(),
               job.getUsersUpdated(), job.getUsersDeleted(), job.getUserCandidates(), job.getUsersSkipped(), job.getUsersReturned(), job.getUsersWithoutIdentity(),
               job.getIdentitiesRemoved(), job.getIdentitiesFailed(), job.getIdentitiesSkipped()));
      }
   }

   private void cleanOrganizations(final AdminJob job, final int months) {
      // organizations without their own database configuration share one storage, the id does not matter
      final DataStorage userStorage = getDataStorage("");
      final DaoContextSnapshot systemDao = storageFactory.getDaoContextSnapshot(systemStorage, userStorage, NO_WORKSPACE);

      final List<Organization> inactive = findInactiveOrganizations(systemDao, months);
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
            removeOrganizationFromUsers(systemDao, organization);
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

   // the organization is already deleted here, an id left in the users is removed by the user cleanup
   private void removeOrganizationFromUsers(final DaoContextSnapshot systemDao, final Organization organization) {
      try {
         systemDao.getUserDao().removeOrganization(organization.getId());
      } catch (Exception e) {
         log.log(Level.WARNING, "Unable to remove deleted organization " + organization.getCode() + " (" + organization.getId() + ") from its users.", e);
      }
   }

   /**
    * @param systemDao
    *       gives the system storage and the storage shared by the organizations without their own database configuration
    */
   private List<Organization> findInactiveOrganizations(final DaoContextSnapshot systemDao, final int months) {
      final List<String> whitelistedDomains = configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_DOMAINS);
      final List<String> whitelistedEmails = configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_EMAILS);

      final Map<String, User> usersById = systemDao.getUserDao().getAllUsers().stream().collect(Collectors.toMap(User::getId, user -> user, (first, second) -> first));
      final Map<String, ZonedDateTime> usersLastLogins = systemDao.getUserLoginDao().getUsersLastLogins();

      final Set<String> systemOrganizations = InactiveOrganizations.systemOrganizations(configurationProducer);

      return systemDao.getOrganizationDao().getAllOrganizations().stream().filter(organization -> {
         if (systemOrganizations.contains(organization.getId())) {
            return false;
         }
         try {
            // the teams and the payments are in the storage of their organization
            final DaoContextSnapshot organizationDao = storageFactory.getDaoContextSnapshot(systemStorage, getDataStorage(organization.getId()), new Workspace(organization, null));
            // the codes of projects are only shown in the list, they do not decide anything
            final OrganizationLoginsInfo info = InactiveOrganizations.loginsInfo(organization, usersById, usersLastLogins,
                  () -> organizationDao.getGroupDao().getAllGroups(organization.getId()), Set.of());
            return InactiveOrganizations.isInactive(info, months, whitelistedDomains, whitelistedEmails)
                  // asked last, it reads the payments of the organization
                  && !InactiveOrganizations.hadPaidLicense(organizationDao.getPaymentDao().getPayments(organization.getId()))
                  // a license set in the administration is stored in the shared storage whatever the storage of the organization is
                  && !InactiveOrganizations.hadPaidLicense(systemDao.getPaymentDao().getPayments(organization.getId()));
         } catch (Exception e) {
            log.log(Level.WARNING, "Unable to read the teams or the payments of organization " + organization.getCode() + " (" + organization.getId() + "), it is kept.", e);
            return false;
         }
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
