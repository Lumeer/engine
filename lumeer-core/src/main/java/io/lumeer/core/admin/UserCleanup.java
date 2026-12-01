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
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.User;
import io.lumeer.api.model.UserCleanupIdentity;
import io.lumeer.core.admin.UserCleanupSelection.Rules;
import io.lumeer.core.admin.UserCleanupSelection.UserClass;
import io.lumeer.core.auth.Auth0IdentityRemover;
import io.lumeer.core.auth.Auth0PrecheckException;
import io.lumeer.core.auth.Auth0RemovalResult;
import io.lumeer.core.auth.Auth0WaitHook;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.UserCleanupIdentityDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.dao.UserLoginDao;
import io.lumeer.storage.api.dao.UserNotificationDao;

import org.bson.types.ObjectId;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Deletes the users who belong to no organization and are not protected: removes the ids of organizations
 * that no longer exist from all users, selects the candidates and deletes them one at a time, first from
 * the database and then from Auth0. One instance serves one run on one thread.
 *
 * Nothing is announced to anybody, the storage is expected not to fire any events.
 */
public final class UserCleanup {

   /** this many Auth0 identities in a row that could not be deleted stop the run */
   static final int MAX_CONSECUTIVE_FAILURES = 5;

   /** this many Auth0 identities in a row that could not be deleted because of the rate limit stop the run */
   static final int MAX_CONSECUTIVE_RATE_LIMITED = 3;

   private static final Logger log = Logger.getLogger(UserCleanup.class.getName());

   /**
    * Stores the state of the job, so that it can be watched and is not considered interrupted.
    */
   @FunctionalInterface
   public interface Progress {

      void save(AdminJob job);
   }

   /**
    * What the selection of the users is made of, read from the storage at one moment.
    */
   public static final class Inputs {

      private final Collection<User> users;
      private final Set<String> existingOrganizationIds;
      private final Set<String> memberUserIds;
      private final boolean dataComplete;
      private final Map<String, ZonedDateTime> lastLogins;

      /**
       * @param existingOrganizationIds
       *       ids of all the organizations that exist
       * @param memberUserIds
       *       ids of all the users named in the permissions of an existing organization or in any of its teams
       * @param dataComplete
       *       false when the permissions or the teams of any organization could not be read
       * @param lastLogins
       *       the most recent login by the id of the user
       */
      public Inputs(final Collection<User> users, final Set<String> existingOrganizationIds, final Set<String> memberUserIds,
            final boolean dataComplete, final Map<String, ZonedDateTime> lastLogins) {
         this.users = users;
         this.existingOrganizationIds = existingOrganizationIds;
         this.memberUserIds = memberUserIds;
         this.dataComplete = dataComplete;
         this.lastLogins = lastLogins;
      }

      public Collection<User> getUsers() {
         return users;
      }

      public Set<String> getExistingOrganizationIds() {
         return existingOrganizationIds;
      }

      public Set<String> getMemberUserIds() {
         return memberUserIds;
      }

      public boolean isDataComplete() {
         return dataComplete;
      }

      public Map<String, ZonedDateTime> getLastLogins() {
         return lastLogins;
      }
   }

   private final UserDao userDao;
   private final UserLoginDao userLoginDao;
   private final UserNotificationDao userNotificationDao;
   private final UserCleanupIdentityDao identityDao;
   private final OrganizationDao organizationDao;
   private final Auth0IdentityRemover identityRemover;
   private final Supplier<Inputs> inputsSource;
   private final Rules rules;
   private final Clock clock;
   private final Progress progress;

   private long lastSave;
   private int consecutiveFailures;
   private int consecutiveRateLimited;

   /**
    * @param inputsSource
    *       reads the inputs of the selection from the storage, asked before anything is changed and again for the selection
    */
   public UserCleanup(final UserDao userDao, final UserLoginDao userLoginDao, final UserNotificationDao userNotificationDao,
         final UserCleanupIdentityDao identityDao, final OrganizationDao organizationDao, final Auth0IdentityRemover identityRemover,
         final Supplier<Inputs> inputsSource, final Rules rules, final Clock clock, final Progress progress) {
      this.userDao = userDao;
      this.userLoginDao = userLoginDao;
      this.userNotificationDao = userNotificationDao;
      this.identityDao = identityDao;
      this.organizationDao = organizationDao;
      this.identityRemover = identityRemover;
      this.inputsSource = inputsSource;
      this.rules = rules;
      this.clock = clock;
      this.progress = progress;
   }

   /**
    * Refuses inputs that cannot be true or are not complete. The storage answers with nothing instead of an error when it cannot read,
    * and with no logins or no organizations every protected user would become a candidate. With the members of an organization
    * missing nobody would be selected, which must not look like a run that found nobody.
    *
    * @throws IllegalStateException
    *       with a message for the administrator
    */
   public static void checkInputs(final Inputs inputs) {
      if (inputs.getUsers() == null || inputs.getExistingOrganizationIds() == null || inputs.getMemberUserIds() == null || inputs.getLastLogins() == null) {
         throw new IllegalStateException("The users, their logins or the organizations could not be read, no user can be selected for deletion.");
      }
      if (inputs.getExistingOrganizationIds().isEmpty()) {
         throw new IllegalStateException("No organization was found, no user can be selected for deletion.");
      }
      if (!inputs.getUsers().isEmpty() && inputs.getLastLogins().isEmpty()) {
         throw new IllegalStateException("There are users, but no login records were found, no user can be selected for deletion.");
      }
      if (!inputs.isDataComplete()) {
         throw new IllegalStateException("The members of an organization could not be read, no user was selected for deletion.");
      }
   }

   /**
    * Classifies all the users of the inputs, the preview and the job both select this way.
    *
    * @throws IllegalStateException
    *       when the inputs are refused, see {@link #checkInputs(Inputs)}
    */
   public static UserCleanupSelection.Result select(final Inputs inputs, final Rules rules, final ZonedDateTime now) {
      checkInputs(inputs);
      return UserCleanupSelection.select(inputs.getUsers(), inputs.getExistingOrganizationIds(), inputs.getMemberUserIds(), inputs.isDataComplete(),
            inputs.getLastLogins(), rules, now);
   }

   /**
    * @return ids of the users named in the permissions of the organization whatever their role, null when the permissions cannot be told
    */
   public static Set<String> organizationUserIds(final Organization organization) {
      if (organization == null || organization.getPermissions() == null || organization.getPermissions().getUserPermissions() == null) {
         return null;
      }
      return organization.getPermissions().getUserPermissions().stream()
                         .filter(Objects::nonNull)
                         .map(Permission::getId)
                         .filter(Objects::nonNull)
                         .collect(Collectors.toSet());
   }

   /**
    * Runs the whole cleanup and keeps the phase and the counters of the job up to date.
    *
    * @throws IllegalStateException
    *       when the run cannot start or had to be stopped, with a message for the administrator
    */
   public void run(final AdminJob job) {
      try {
         identityRemover.precheck();
      } catch (Auth0PrecheckException e) {
         throw new IllegalStateException(e.getMessage(), e);
      }

      // the references are read before the organizations, an organization created in between is not among them and stays
      final Set<String> referencedOrganizationIds = userDao.getReferencedOrganizationIds();
      final Inputs inputsBeforeChanges = inputsSource.get();
      checkInputs(inputsBeforeChanges);
      final Set<String> existingOrganizationIds = inputsBeforeChanges.getExistingOrganizationIds();

      finishPreviousRuns(job);

      final Set<String> missingOrganizationIds = referencedOrganizationIds.stream()
                                                                          .filter(id -> id != null && !existingOrganizationIds.contains(id))
                                                                          .collect(Collectors.toSet());
      // called with nothing to remove as well, it also converts the users stored in the legacy form
      job.setUsersUpdated((int) userDao.removeOrganizationsAndConvertLegacy(missingOrganizationIds));

      savePhase(job, AdminJob.Phase.FINDING_USERS);
      final Inputs inputs = inputsSource.get();
      final List<User> candidates = select(inputs, rules, now()).getCandidateUsers();
      job.setUserCandidates(candidates.size());

      savePhase(job, AdminJob.Phase.DELETING_USERS);
      for (final User candidate : candidates) {
         deleteUser(job, candidate, inputs);
         saveProgress(job);
      }
   }

   /**
    * Removes the records of identities that a user holds again and finishes what a run that crashed left behind.
    * No identity is deleted in Auth0 here, a record left pending stays listed as not attempted.
    */
   private void finishPreviousRuns(final AdminJob job) {
      final Set<String> finishedUserIds = new HashSet<>();
      for (final UserCleanupIdentity identity : identityDao.getAll()) {
         try {
            if (isHeldAgain(identity.getAuthId(), identity.getEmail())) {
               identityDao.remove(identity.getAuthId());
            } else if (identity.getState() == UserCleanupIdentity.State.PENDING && identity.getUserId() != null && identity.getCreatedAt() != null
                  && finishedUserIds.add(identity.getUserId()) && userDao.getUserById(identity.getUserId()) == null) {
               // the record was stored before the user was deleted, nothing newer belongs to the deleted user
               deleteLoginsAndNotifications(identity.getUserId(), identity.getCreatedAt().toInstant());
            }
         } catch (Exception e) {
            log.log(Level.WARNING, "Unable to finish the previous user cleanup of user " + identity.getUserId() + ".", e);
            job.setFailed(job.getFailed() + 1);
         }
      }
   }

   private void deleteUser(final AdminJob job, final User candidate, final Inputs inputs) {
      final String userId = candidate.getId();
      final List<String> storedAuthIds = new ArrayList<>();
      boolean deleteCalled = false;
      try {
         final User user = userDao.getUserById(userId);
         if (user == null || !isStillCandidate(user, inputs)) {
            job.setUsersSkipped(job.getUsersSkipped() + 1);
            return;
         }

         // after the delete the identities are known only from these records
         final Set<String> authIds = userDao.getUserAuthIds(userId).stream()
                                            .filter(authId -> authId != null && !authId.isBlank())
                                            .collect(Collectors.toCollection(TreeSet::new));
         // whatever is written for the user from now on belongs to somebody who came back
         final Instant beforeDelete = clock.instant();
         final ZonedDateTime storedAt = ZonedDateTime.ofInstant(beforeDelete, ZoneOffset.UTC);
         for (final String authId : authIds) {
            identityDao.upsert(new UserCleanupIdentity(authId, userId, user.getEmail(), UserCleanupIdentity.State.PENDING, null, storedAt, storedAt));
            storedAuthIds.add(authId);
         }

         deleteCalled = true;
         if (!userDao.deleteUserWithoutOrganizations(userId)) {
            storedAuthIds.forEach(identityDao::remove);
            job.setUsersSkipped(job.getUsersSkipped() + 1);
            return;
         }
         job.setUsersDeleted(job.getUsersDeleted() + 1);
         log.info("User cleanup deleted user " + userId + ".");

         // a login that overlapped the delete has stored the user again, then everything belongs to that user
         if (userDao.getUserById(userId) == null) {
            deleteLoginsAndNotifications(userId, beforeDelete);
         }

         if (authIds.isEmpty()) {
            job.setUsersWithoutIdentity(job.getUsersWithoutIdentity() + 1);
         } else {
            removeIdentities(job, user.getEmail(), authIds);
         }
      } catch (StoppedException e) {
         throw e;
      } catch (Exception e) {
         log.log(Level.WARNING, "Unable to delete user " + userId + ".", e);
         job.setFailed(job.getFailed() + 1);
         if (!deleteCalled) {
            removeRecordsOfKeptUser(userId, storedAuthIds);
         }
      }
   }

   private void removeRecordsOfKeptUser(final String userId, final List<String> authIds) {
      try {
         authIds.forEach(identityDao::remove);
      } catch (Exception e) {
         // the user holds the identities, the next run removes the records
         log.log(Level.WARNING, "Unable to remove the identity records of user " + userId + " who was not deleted.", e);
      }
   }

   /**
    * Decides again with the user and the organizations as they are now. The teams and the logins are those of the selection.
    * Only what concerns the user is read, a read that fails throws and the user is kept.
    */
   private boolean isStillCandidate(final User user, final Inputs inputs) {
      // a permission can be granted without touching the list of organizations of the user
      if (!organizationDao.getOrganizationIdsWithUserPermission(user.getId()).isEmpty()) {
         return false;
      }
      return UserCleanupSelection.classify(user, existingOrganizationIds(user), inputs.getMemberUserIds(), inputs.isDataComplete(), inputs.getLastLogins(), rules, now())
                                 .getUserClass() == UserClass.CANDIDATE;
   }

   /**
    * @return those of the organizations in the list of the user that exist, a login during the run puts a new one there
    */
   private Set<String> existingOrganizationIds(final User user) {
      final Set<String> organizationIds = Objects.requireNonNullElse(user.getOrganizations(), Set.<String>of()).stream()
                                                 .filter(id -> id != null && ObjectId.isValid(id))
                                                 .collect(Collectors.toSet());
      if (organizationIds.isEmpty()) {
         return Set.of();
      }
      return organizationDao.getOrganizationsByIds(organizationIds).stream().map(Organization::getId).collect(Collectors.toSet());
   }

   private void deleteLoginsAndNotifications(final String userId, final Instant before) {
      userLoginDao.deleteUserLogins(userId, before);
      userNotificationDao.removeUserNotifications(userId, before);
   }

   /**
    * Deletes the identities of a user who is already deleted from the database. A failure that is not caused by the rate limit
    * counts towards stopping the run and so does anything unexpected. A failure caused by the rate limit is counted on its own,
    * a few of them in a row stop the run as well, otherwise every remaining user would be deleted with the identities left behind.
    * A removed identity starts both counts again, an identity that was not attempted changes nothing.
    */
   private void removeIdentities(final AdminJob job, final String email, final Set<String> authIds) {
      boolean returned = false;
      try {
         for (final String authId : authIds) {
            returned |= removeIdentity(job, email, authId);
            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
               throw new StoppedException("Stopped after " + consecutiveFailures + " Auth0 identities in a row could not be deleted. "
                     + "The users deleted so far stay deleted, their identities are in the list of identities that were not deleted.");
            }
            if (consecutiveRateLimited >= MAX_CONSECUTIVE_RATE_LIMITED) {
               throw new StoppedException("Auth0 keeps limiting the rate of requests, the cleanup was stopped. "
                     + "The users deleted so far stay deleted, their identities are in the list of identities that were not deleted.");
            }
         }
      } finally {
         if (returned) {
            job.setUsersReturned(job.getUsersReturned() + 1);
         }
      }
   }

   /**
    * @return true when a user holds the identity or the email again
    */
   private boolean removeIdentity(final AdminJob job, final String email, final String authId) {
      try {
         if (isHeldAgain(authId, email)) {
            identityDao.remove(authId);
            return true;
         }

         final WaitHook waitHook = new WaitHook(job, email);
         final Auth0RemovalResult result = identityRemover.deleteIdentity(authId, waitHook);
         switch (result.getStatus()) {
            case REMOVED:
               job.setIdentitiesRemoved(job.getIdentitiesRemoved() + 1);
               consecutiveFailures = 0;
               consecutiveRateLimited = 0;
               removeRecordOfRemovedIdentity(authId);
               return false;
            case SKIPPED:
               identityDao.remove(authId);
               if (!waitHook.heldAgain) {
                  job.setIdentitiesSkipped(job.getIdentitiesSkipped() + 1);
               }
               return waitHook.heldAgain;
            default:
               identityDao.markFailed(authId, result.getMessage());
               job.setIdentitiesFailed(job.getIdentitiesFailed() + 1);
               if (result.isRateLimited()) {
                  consecutiveRateLimited++;
               } else {
                  consecutiveFailures++;
               }
               return false;
         }
      } catch (Exception e) {
         log.log(Level.WARNING, "Unable to delete an Auth0 identity of a deleted user.", e);
         job.setIdentitiesFailed(job.getIdentitiesFailed() + 1);
         consecutiveFailures++;
         try {
            identityDao.markFailed(authId, String.valueOf(e.getMessage()));
         } catch (Exception ignored) {
            // the record stays pending and is listed as not attempted
         }
         return false;
      }
   }

   private void removeRecordOfRemovedIdentity(final String authId) {
      try {
         identityDao.remove(authId);
      } catch (Exception e) {
         // the identity is gone, the record stays listed as not attempted until an administrator removes it
         log.log(Level.WARNING, "Unable to remove the record of an Auth0 identity that was deleted.", e);
      }
   }

   private boolean isHeldAgain(final String authId, final String email) {
      return isHeldAgain(userDao, authId, email);
   }

   /**
    * @return true when a user holds the Auth0 identity or the email, whatever the letter case of the email
    */
   public static boolean isHeldAgain(final UserDao userDao, final String authId, final String email) {
      return userDao.existsUserWithAuthId(authId) || userDao.existsUserWithEmail(InactiveOrganizations.normalizeEmail(email));
   }

   private ZonedDateTime now() {
      return ZonedDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
   }

   private void savePhase(final AdminJob job, final AdminJob.Phase phase) {
      job.setPhase(phase);
      progress.save(job);
      lastSave = clock.millis();
   }

   private void saveProgress(final AdminJob job) {
      if (clock.millis() - lastSave > AdminJobRunner.SAVE_INTERVAL_MILLIS) {
         try {
            progress.save(job);
         } catch (Exception e) {
            log.log(Level.WARNING, "Unable to store the progress of the administration job " + job.getName() + ".", e);
         }
         lastSave = clock.millis();
      }
   }

   private final class WaitHook implements Auth0WaitHook {

      private final AdminJob job;
      private final String email;
      private boolean heldAgain;

      private WaitHook(final AdminJob job, final String email) {
         this.job = job;
         this.email = email;
      }

      @Override
      public void waiting() {
         saveProgress(job);
      }

      @Override
      public boolean mayStillDelete(final String authId) {
         heldAgain = isHeldAgain(authId, email);
         return !heldAgain;
      }
   }

   private static final class StoppedException extends IllegalStateException {

      private StoppedException(final String message) {
         super(message);
      }
   }
}
