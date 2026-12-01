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
package io.lumeer.core.facade;

import io.lumeer.api.model.AdminJob;
import io.lumeer.api.model.UserCleanupIdentity;
import io.lumeer.api.model.UserCleanupLeftover;
import io.lumeer.api.model.UserCleanupPreview;
import io.lumeer.core.admin.AdminJobRunner;
import io.lumeer.core.admin.AdminJobStore;
import io.lumeer.core.admin.UserCleanup;
import io.lumeer.core.admin.UserCleanupSelection;
import io.lumeer.core.auth.Auth0Filter;
import io.lumeer.core.auth.Auth0IdentityRemover;
import io.lumeer.core.auth.Auth0PrecheckException;
import io.lumeer.core.auth.Auth0RemoverConfiguration;
import io.lumeer.core.exception.BadFormatException;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.storage.api.dao.UserCleanupIdentityDao;
import io.lumeer.storage.api.dao.UserDao;

import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Starts and watches the cleanup jobs of the administration interface. They touch all organizations,
 * hence every public method must start with {@link io.lumeer.core.auth.PermissionsChecker#checkSystemPermission()}.
 */
@RequestScoped
public class AdminCleanupFacade extends AbstractFacade {

   @Inject
   private AdminJobRunner jobRunner;

   @Inject
   private AdminJobStore jobStore;

   @Inject
   private DefaultConfigurationProducer configurationProducer;

   @Inject
   private UserDao userDao;

   @Inject
   private UserCleanupIdentityDao userCleanupIdentityDao;

   @Inject
   private HttpServletRequest request;

   public AdminJob getOrganizationsCleanup() {
      permissionsChecker.checkSystemPermission();

      return jobStore.get(AdminJob.ORGANIZATIONS_CLEANUP);
   }

   /**
    * Starts deleting all organizations where nobody has logged in for the given number of months.
    */
   public AdminJob startOrganizationsCleanup(final int months) {
      permissionsChecker.checkSystemPermission();

      return started(jobRunner.startOrganizationsCleanup(months));
   }

   public AdminJob getOrphans() {
      permissionsChecker.checkSystemPermission();

      return jobStore.get(AdminJob.ORPHANS);
   }

   /**
    * Starts counting what deleted organizations, projects, tables and link types left behind.
    *
    * @param remove
    *       true to remove it as well
    */
   public AdminJob startOrphans(final boolean remove) {
      permissionsChecker.checkSystemPermission();

      return started(jobRunner.startOrphans(remove));
   }

   public AdminJob getUsersCleanup() {
      permissionsChecker.checkSystemPermission();

      return jobStore.get(AdminJob.USERS_CLEANUP);
   }

   /**
    * Starts deleting all users who belong to no organization and did not log in for the given number of months.
    * Nothing is started when Auth0 identities cannot be deleted, the reason is in the message of the exception.
    */
   public AdminJob startUsersCleanup(final int months) {
      permissionsChecker.checkSystemPermission();

      if (jobRunner.isAnyJobRunning()) {
         return started(null);
      }

      // the job runs outside of the request, so the configuration and the user are read here
      final Auth0IdentityRemover identityRemover = Auth0IdentityRemover.forConfiguration(auth0Configuration(request.getServletContext(),
            System.getenv(Auth0Filter.SKIP_SECURITY) != null, configurationProducer.get(DefaultConfigurationProducer.USER_CLEANUP_AUTH0_DELETE)));
      try {
         identityRemover.precheck();
      } catch (Auth0PrecheckException e) {
         throw new BadFormatException(e.getMessage());
      }

      return started(jobRunner.startUsersCleanup(months, identityRemover, getCurrentUserId()));
   }

   /**
    * Tells what the user cleanup would do now, without changing anything. The job selects the users again when it starts.
    */
   public UserCleanupPreview getUsersCleanupPreview(final int months) {
      permissionsChecker.checkSystemPermission();

      try {
         return toPreview(UserCleanup.select(jobRunner.collectUsersCleanupInputs(), jobRunner.getUsersCleanupRules(months), ZonedDateTime.now()));
      } catch (IllegalStateException e) {
         throw new BadFormatException(e.getMessage());
      }
   }

   /**
    * @return the Auth0 identities of deleted users that were not deleted, the oldest first
    */
   public List<UserCleanupLeftover> getUsersCleanupLeftovers() {
      permissionsChecker.checkSystemPermission();

      final boolean running = isUsersCleanupRunning();
      return userCleanupIdentityDao.getAll().stream()
                                   .map(identity -> toLeftover(identity, running, isInUse(identity)))
                                   .collect(Collectors.toList());
   }

   /**
    * Removes the identity from the list of those that were not deleted. The identity itself is not touched.
    */
   public void removeUsersCleanupLeftover(final String authId) {
      permissionsChecker.checkSystemPermission();
      checkLeftoversCanBeRemoved();

      if (authId == null || authId.isBlank()) {
         throw new BadFormatException("The Auth0 id of the identity is missing.");
      }
      userCleanupIdentityDao.remove(authId);
   }

   /**
    * Empties the list of identities that were not deleted. The identities themselves are not touched.
    */
   public void removeUsersCleanupLeftovers() {
      permissionsChecker.checkSystemPermission();
      checkLeftoversCanBeRemoved();

      userCleanupIdentityDao.removeAll();
   }

   private boolean isUsersCleanupRunning() {
      return jobStore.get(AdminJob.USERS_CLEANUP).getState() == AdminJob.State.RUNNING;
   }

   // the running job stores a record before it deletes a user, without the record the identity of that user would never be reported
   private void checkLeftoversCanBeRemoved() {
      if (isUsersCleanupRunning()) {
         throw new BadFormatException("The user cleanup is running, the list of identities cannot be changed now.");
      }
   }

   private boolean isInUse(final UserCleanupIdentity identity) {
      return UserCleanup.isHeldAgain(userDao, identity.getAuthId(), identity.getEmail());
   }

   /**
    * Security is off only with the explicit switch. Missing parameters are passed on as they are, so that the precheck fails on them.
    *
    * @param deletionSetting
    *       the value of the configuration key that enables the deletion in Auth0, only true in any letter case enables it
    */
   static Auth0RemoverConfiguration auth0Configuration(final ServletContext servletContext, final boolean securityOff, final String deletionSetting) {
      return new Auth0RemoverConfiguration(
            servletContext.getInitParameter(Auth0Filter.DOMAIN_PARAMETER),
            servletContext.getInitParameter(Auth0Filter.BACKEND_CLIENT_ID_PARAMETER),
            servletContext.getInitParameter(Auth0Filter.BACKEND_CLIENT_SECRET_PARAMETER),
            securityOff,
            deletionSetting != null && "true".equalsIgnoreCase(deletionSetting.trim()));
   }

   static UserCleanupPreview toPreview(final UserCleanupSelection.Result result) {
      final Map<String, Integer> protectedCounts = new LinkedHashMap<>();
      result.getProtectedCounts().forEach((reason, count) -> protectedCounts.put(reason.name(), count));

      final List<UserCleanupPreview.Candidate> candidates = result.getCandidates().stream()
                                                                  .map(decision -> new UserCleanupPreview.Candidate(decision.getUser().getId(), decision.getUser().getEmail(),
                                                                        toMillis(decision.getLastLogin()), toMillis(decision.getCreatedAt())))
                                                                  .collect(Collectors.toList());

      return new UserCleanupPreview(result.getMonths(), result.getUsersCount(), result.getMembersCount(), result.getWithoutOrganizationCount(),
            result.getProtectedCount(), protectedCounts, candidates);
   }

   /**
    * @param running
    *       true when the user cleanup is running, a record that is not failed may be the one it is working on then
    */
   static UserCleanupLeftover toLeftover(final UserCleanupIdentity identity, final boolean running, final boolean inUse) {
      final UserCleanupLeftover.State state;
      if (identity.getState() == UserCleanupIdentity.State.FAILED) {
         state = UserCleanupLeftover.State.FAILED;
      } else {
         state = running ? UserCleanupLeftover.State.PENDING : UserCleanupLeftover.State.NOT_ATTEMPTED;
      }

      return new UserCleanupLeftover(identity.getAuthId(), identity.getUserId(), identity.getEmail(), state, identity.getError(),
            toMillis(identity.getCreatedAt()), toMillis(identity.getUpdatedAt()), inUse);
   }

   private static Long toMillis(final ZonedDateTime time) {
      return time != null ? time.toInstant().toEpochMilli() : null;
   }

   private AdminJob started(final AdminJob job) {
      if (job == null) {
         throw new BadFormatException("Another administration job is running.");
      }
      return job;
   }
}
