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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.AdminJob;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.User;
import io.lumeer.api.model.UserCleanupIdentity;
import io.lumeer.core.admin.UserCleanupSelection.Rules;
import io.lumeer.core.auth.Auth0IdentityRemover;
import io.lumeer.core.auth.Auth0PrecheckException;
import io.lumeer.core.auth.Auth0RemovalResult;
import io.lumeer.core.auth.Auth0RemoverConfiguration;
import io.lumeer.core.auth.Auth0WaitHook;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.UserCleanupIdentityDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.dao.UserLoginDao;
import io.lumeer.storage.api.dao.UserNotificationDao;

import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.logging.Level;
import java.util.logging.Logger;

public class UserCleanupTest {

   // the tests of failures would fill the build log with stack traces
   private static final Logger TESTED_LOG = Logger.getLogger(UserCleanup.class.getName());
   private static Level testedLogLevel;

   @BeforeAll
   public static void silenceLog() {
      testedLogLevel = TESTED_LOG.getLevel();
      TESTED_LOG.setLevel(Level.OFF);
   }

   @AfterAll
   public static void restoreLog() {
      TESTED_LOG.setLevel(testedLogLevel);
   }

   private static final String EXISTING_ORGANIZATION = "5aedf1030b4e0ec3f46502d1";
   private static final String DELETED_ORGANIZATION = "5aedf1030b4e0ec3f46502d2";

   private final MutableClock clock = new MutableClock(Instant.parse("2026-06-01T10:00:00Z"));
   private final ZonedDateTime now = ZonedDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);

   private final UserDao userDao = mock(UserDao.class);
   private final UserLoginDao userLoginDao = mock(UserLoginDao.class);
   private final UserNotificationDao userNotificationDao = mock(UserNotificationDao.class);
   private final UserCleanupIdentityDao identityDao = mock(UserCleanupIdentityDao.class);
   private final OrganizationDao organizationDao = mock(OrganizationDao.class);
   private final Auth0IdentityRemover remover = mock(Auth0IdentityRemover.class);

   /** what the storage holds */
   private final Map<String, User> users = new LinkedHashMap<>();
   private final Map<String, Set<String>> authIds = new HashMap<>();
   private final Map<String, UserCleanupIdentity> identities = new LinkedHashMap<>();
   private final List<Organization> organizations = new ArrayList<>();
   private final Map<String, ZonedDateTime> lastLogins = new HashMap<>();
   private final Set<String> referencedOrganizations = new HashSet<>(Set.of(EXISTING_ORGANIZATION));
   private final Set<String> heldAuthIds = new HashSet<>();
   private final Set<String> heldEmails = new HashSet<>();

   /** what the selection is given, the members and the completeness are set by the tests */
   private final Set<String> members = new HashSet<>();
   private boolean dataComplete = true;
   private int inputsRead;

   private final List<AdminJob.Phase> savedPhases = new ArrayList<>();
   private final AdminJob job = new AdminJob(AdminJob.USERS_CLEANUP);

   @BeforeEach
   public void prepareStorage() {
      organizations.add(organization(EXISTING_ORGANIZATION));
      // somebody who belongs to an organization and logs in, so that the inputs are plausible
      final User member = user("member@example.com", now.minusYears(3), EXISTING_ORGANIZATION);
      lastLogins.put(member.getId(), now.minusDays(1));

      when(userDao.getUserById(anyString())).thenAnswer(invocation -> users.get(invocation.<String>getArgument(0)));
      when(userDao.getUserAuthIds(anyString())).thenAnswer(invocation -> new HashSet<>(authIds.getOrDefault(invocation.<String>getArgument(0), Set.of())));
      when(userDao.deleteUserWithoutOrganizations(anyString())).thenAnswer(invocation -> {
         final User user = users.get(invocation.<String>getArgument(0));
         if (user == null || (user.getOrganizations() != null && !user.getOrganizations().isEmpty())) {
            return false;
         }
         users.remove(user.getId());
         return true;
      });
      when(userDao.getReferencedOrganizationIds()).thenAnswer(invocation -> new HashSet<>(referencedOrganizations));
      when(userDao.existsUserWithAuthId(anyString())).thenAnswer(invocation -> heldAuthIds.contains(invocation.<String>getArgument(0)));
      when(userDao.existsUserWithEmail(anyString())).thenAnswer(invocation -> heldEmails.contains(invocation.<String>getArgument(0)));
      when(organizationDao.getAllOrganizations()).thenAnswer(invocation -> new ArrayList<>(organizations));
      when(organizationDao.getOrganizationIdsWithUserPermission(anyString())).thenAnswer(invocation -> organizations.stream()
            .filter(organization -> UserCleanup.organizationUserIds(organization).contains(invocation.<String>getArgument(0)))
            .map(Organization::getId)
            .collect(Collectors.toSet()));
      when(organizationDao.getOrganizationsByIds(any())).thenAnswer(invocation -> organizations.stream()
            .filter(organization -> invocation.<Collection<String>>getArgument(0).contains(organization.getId()))
            .collect(Collectors.toList()));

      when(identityDao.upsert(any())).thenAnswer(invocation -> {
         final UserCleanupIdentity identity = invocation.getArgument(0);
         identities.put(identity.getAuthId(), identity);
         return identity;
      });
      when(identityDao.markFailed(anyString(), any())).thenAnswer(invocation -> {
         final UserCleanupIdentity identity = identities.get(invocation.<String>getArgument(0));
         if (identity == null) {
            return false;
         }
         identities.put(identity.getAuthId(), new UserCleanupIdentity(identity.getAuthId(), identity.getUserId(), identity.getEmail(),
               UserCleanupIdentity.State.FAILED, invocation.getArgument(1), identity.getCreatedAt(), now));
         return true;
      });
      when(identityDao.remove(anyString())).thenAnswer(invocation -> identities.remove(invocation.<String>getArgument(0)) != null);
      when(identityDao.getAll()).thenAnswer(invocation -> new ArrayList<>(identities.values()));

      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.removed());
   }

   @Test
   public void userWithTwoIdentitiesOneRejected() {
      final User user = candidate("gone@example.com", "auth0|one", "auth0|two");
      when(remover.deleteIdentity(eq("auth0|two"), any())).thenReturn(Auth0RemovalResult.failed("403: Insufficient scope"));

      run();

      assertThat(users).doesNotContainKey(user.getId());
      verify(userLoginDao).deleteUserLogins(user.getId(), clock.instant());
      verify(userNotificationDao).removeUserNotifications(user.getId(), clock.instant());
      assertThat(identities).containsOnlyKeys("auth0|two");
      final UserCleanupIdentity leftover = identities.get("auth0|two");
      assertThat(leftover.getState()).isEqualTo(UserCleanupIdentity.State.FAILED);
      assertThat(leftover.getError()).isEqualTo("403: Insufficient scope");
      assertThat(leftover.getEmail()).isEqualTo("gone@example.com");
      assertThat(leftover.getUserId()).isEqualTo(user.getId());
      assertThat(job.getUserCandidates()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getIdentitiesFailed()).isEqualTo(1);
      assertThat(job.getUsersSkipped()).isZero();
      assertThat(job.getUsersReturned()).isZero();
      assertThat(job.getUsersWithoutIdentity()).isZero();
      assertThat(job.getFailed()).isZero();
   }

   @Test
   public void keepsMembersAndProtectedUsers() {
      final User recent = candidate("recent@example.com", "auth0|recent");
      lastLogins.put(recent.getId(), now.minusMonths(11));
      final User administrator = candidate("Admin@Example.com", "auth0|admin");

      run();

      assertThat(users).containsKeys(recent.getId(), administrator.getId());
      assertThat(users).hasSize(3);
      assertThat(job.getUserCandidates()).isZero();
      verify(userDao, never()).deleteUserWithoutOrganizations(anyString());
      verify(remover, never()).deleteIdentity(anyString(), any());
      assertThat(identities).isEmpty();
   }

   @Test
   public void removesOnlyOrganizationsThatDoNotExist() {
      referencedOrganizations.add(DELETED_ORGANIZATION);
      when(userDao.removeOrganizationsAndConvertLegacy(any())).thenReturn(7L);

      run();

      final InOrder order = inOrder(userDao, organizationDao);
      order.verify(userDao).getReferencedOrganizationIds();
      order.verify(organizationDao).getAllOrganizations();
      order.verify(userDao).removeOrganizationsAndConvertLegacy(Set.of(DELETED_ORGANIZATION));
      assertThat(job.getUsersUpdated()).isEqualTo(7);
   }

   @Test
   public void organizationCreatedAfterTheReferencesWereReadIsNotRemoved() {
      // the users were read before the organization existed, so its id is not among the references
      organizations.add(organization("5aedf1030b4e0ec3f46502d3"));

      run();

      verify(userDao).removeOrganizationsAndConvertLegacy(Set.of());
   }

   @Test
   public void savesEveryPhase() {
      candidate("gone@example.com", "auth0|one");

      run();

      assertThat(savedPhases).contains(AdminJob.Phase.FINDING_USERS, AdminJob.Phase.DELETING_USERS);
      assertThat(job.getPhase()).isEqualTo(AdminJob.Phase.DELETING_USERS);
   }

   @Test
   public void userWhoGainedOrganizationAfterSelectionIsSkipped() {
      final User user = candidate("back@example.com", "auth0|back");
      final User fresh = new User(user.getId(), user.getName(), user.getEmail(), Set.of(EXISTING_ORGANIZATION));

      // the selection sees the user without an organization, the check before the delete reads the user again
      run(() -> users.put(fresh.getId(), fresh));

      assertThat(users).containsKey(user.getId());
      assertThat(job.getUserCandidates()).isEqualTo(1);
      assertThat(job.getUsersSkipped()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isZero();
      assertThat(identities).isEmpty();
      verify(identityDao, never()).upsert(any());
      verify(userDao, never()).deleteUserWithoutOrganizations(anyString());
      verify(remover, never()).deleteIdentity(anyString(), any());
   }

   @Test
   public void userGrantedOrganizationPermissionAfterSelectionIsSkipped() {
      final User user = candidate("granted@example.com", "auth0|granted");

      run(() -> organizations.get(0).setPermissions(new Permissions(Set.of(new Permission(user.getId(), Set.of())), Set.of())));

      assertThat(users).containsKey(user.getId());
      assertThat(users.get(user.getId()).getOrganizations()).isEmpty();
      assertThat(job.getUsersSkipped()).isEqualTo(1);
      assertThat(identities).isEmpty();
      verify(userDao, never()).deleteUserWithoutOrganizations(anyString());
   }

   @Test
   public void userWhoDisappearedAfterSelectionIsSkipped() {
      final User user = candidate("vanished@example.com", "auth0|vanished");

      run(() -> users.remove(user.getId()));

      assertThat(job.getUsersSkipped()).isEqualTo(1);
      verify(userDao, never()).deleteUserWithoutOrganizations(anyString());
      verify(remover, never()).deleteIdentity(anyString(), any());
   }

   @Test
   public void userIsKeptWhenThePermissionsCannotBeReadBeforeTheDelete() {
      final User broken = candidate("kept@example.com", "auth0|kept");
      final User fine = candidate("gone@example.com", "auth0|gone");
      when(organizationDao.getOrganizationIdsWithUserPermission(broken.getId())).thenThrow(new IllegalStateException("storage down"));

      run();

      assertThat(users).containsKey(broken.getId()).doesNotContainKey(fine.getId());
      assertThat(job.getFailed()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(identities).isEmpty();
      verify(identityDao, never()).upsert(argThat(identity -> broken.getId().equals(identity.getUserId())));
      verify(userDao, never()).deleteUserWithoutOrganizations(broken.getId());
   }

   @Test
   public void userIsKeptWhenTheOrganizationsOfTheUserCannotBeReadBeforeTheDelete() {
      final User user = candidate("kept@example.com", "auth0|kept");
      final User fresh = new User(user.getId(), user.getName(), user.getEmail(), Set.of(DELETED_ORGANIZATION));
      doThrow(new IllegalStateException("storage down")).when(organizationDao).getOrganizationsByIds(any());

      run(() -> users.put(fresh.getId(), fresh));

      assertThat(users).containsKey(user.getId());
      assertThat(job.getFailed()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isZero();
      assertThat(identities).isEmpty();
      verify(userDao, never()).deleteUserWithoutOrganizations(anyString());
   }

   @Test
   public void organizationsAreNotAllReadForEveryCandidate() {
      final List<User> candidates = List.of(candidate("gone1@example.com", "auth0|1"), candidate("gone2@example.com", "auth0|2"), candidate("gone3@example.com", "auth0|3"));

      run();

      assertThat(job.getUsersDeleted()).isEqualTo(3);
      // only the selection reads all the organizations, here through the inputs of the test
      verify(organizationDao, times(inputsRead)).getAllOrganizations();
      candidates.forEach(candidate -> verify(organizationDao).getOrganizationIdsWithUserPermission(candidate.getId()));
      // nobody has an organization in the list, so there is nothing to look up
      verify(organizationDao, never()).getOrganizationsByIds(any());
   }

   @Test
   public void onlyTheOrganizationsOfTheUserAreLookedUpBeforeTheDelete() {
      final User user = candidate("listed@example.com", "auth0|listed");
      final User fresh = new User(user.getId(), user.getName(), user.getEmail(), new HashSet<>(Set.of(DELETED_ORGANIZATION, "not-an-id")));

      run(() -> users.put(fresh.getId(), fresh));

      // none of them exists, so the user is still a candidate and the conditional delete decides
      verify(organizationDao).getOrganizationsByIds(Set.of(DELETED_ORGANIZATION));
      verify(userDao).deleteUserWithoutOrganizations(user.getId());
      assertThat(job.getFailed()).isZero();
   }

   @Test
   public void incompleteDataAbortsBeforeAnythingIsChanged() {
      final User user = candidate("kept@example.com", "auth0|kept");
      referencedOrganizations.add(DELETED_ORGANIZATION);
      dataComplete = false;

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class)
                                   .hasMessage("The members of an organization could not be read, no user was selected for deletion.");

      assertThat(users).containsKey(user.getId());
      assertThat(job.getUserCandidates()).isZero();
      verifyNothingChanged();
   }

   @Test
   public void loginThatRecreatesTheUserKeepsItsLoginRecord() {
      final User user = candidate("returning@example.com", "auth0|returning");
      final Instant beforeDelete = clock.instant();
      doAnswer(invocation -> {
         // the login that overlaps the delete stores the user again and writes a login record
         clock.advanceMillis(500);
         heldAuthIds.add("auth0|returning");
         return true;
      }).when(userDao).deleteUserWithoutOrganizations(user.getId());

      run();

      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getUsersReturned()).isEqualTo(1);
      verify(userLoginDao, never()).deleteUserLogins(anyString(), any());
      verify(userNotificationDao, never()).removeUserNotifications(anyString(), any());
      verify(remover, never()).deleteIdentity(anyString(), any());
      assertThat(identities).isEmpty();
      assertThat(clock.instant()).isAfter(beforeDelete);

      // the next run sees the new login and protects the user
      lastLogins.put(user.getId(), ZonedDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
      heldAuthIds.clear();
      final AdminJob nextJob = new AdminJob(AdminJob.USERS_CLEANUP);
      cleanup(() -> {
      }).run(nextJob);

      assertThat(nextJob.getUserCandidates()).isZero();
      assertThat(users).containsKey(user.getId());
   }

   @Test
   public void loginsAreDeletedOnlyUpToTheInstantBeforeTheDelete() {
      final User user = candidate("gone@example.com", "auth0|one");
      final Instant beforeDelete = clock.instant();
      doAnswer(invocation -> {
         clock.advanceMillis(500);
         users.remove(user.getId());
         return true;
      }).when(userDao).deleteUserWithoutOrganizations(user.getId());

      run();

      verify(userLoginDao).deleteUserLogins(user.getId(), beforeDelete);
      verify(userNotificationDao).removeUserNotifications(user.getId(), beforeDelete);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
   }

   @Test
   public void noLoginRecordsAbortBeforeAnythingIsChanged() {
      candidate("gone@example.com", "auth0|one");
      lastLogins.clear();

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class).hasMessageContaining("login");

      verifyNothingChanged();
   }

   @Test
   public void noOrganizationsAbortBeforeAnythingIsChanged() {
      candidate("gone@example.com", "auth0|one");
      organizations.clear();

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class).hasMessageContaining("organization");

      verifyNothingChanged();
   }

   @Test
   public void inputsAreRefused() {
      final List<User> someUsers = List.of(new User("somebody@example.com"));
      final Map<String, ZonedDateTime> someLogins = Map.of("id", now);

      UserCleanup.checkInputs(new UserCleanup.Inputs(someUsers, Set.of(EXISTING_ORGANIZATION), Set.of(), true, someLogins));
      UserCleanup.checkInputs(new UserCleanup.Inputs(List.of(), Set.of(EXISTING_ORGANIZATION), Set.of(), true, Map.of()));

      assertThatThrownBy(() -> UserCleanup.checkInputs(new UserCleanup.Inputs(someUsers, Set.of(EXISTING_ORGANIZATION), Set.of(), true, Map.of())))
            .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> UserCleanup.checkInputs(new UserCleanup.Inputs(someUsers, Set.of(EXISTING_ORGANIZATION), Set.of(), true, null)))
            .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> UserCleanup.checkInputs(new UserCleanup.Inputs(someUsers, Set.of(), Set.of(), true, someLogins)))
            .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> UserCleanup.checkInputs(new UserCleanup.Inputs(null, Set.of(EXISTING_ORGANIZATION), Set.of(), true, someLogins)))
            .isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> UserCleanup.select(new UserCleanup.Inputs(someUsers, Set.of(), Set.of(), true, someLogins), rules(), now))
            .isInstanceOf(IllegalStateException.class);
      // the preview selects the same way, so it refuses incomplete data with the same message
      assertThatThrownBy(() -> UserCleanup.checkInputs(new UserCleanup.Inputs(someUsers, Set.of(EXISTING_ORGANIZATION), Set.of(), false, someLogins)))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("members of an organization could not be read");
      assertThatThrownBy(() -> UserCleanup.select(new UserCleanup.Inputs(someUsers, Set.of(EXISTING_ORGANIZATION), Set.of(), false, someLogins), rules(), now))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("members of an organization could not be read");
   }

   @Test
   public void selectionOfTheInputsIsTheSharedOne() {
      final User user = candidate("gone@example.com", "auth0|one");

      final UserCleanupSelection.Result result = UserCleanup.select(inputs(), rules(), now);

      assertThat(result.getUsersCount()).isEqualTo(2);
      assertThat(result.getCandidateUsers()).extracting(User::getId).containsExactly(user.getId());
   }

   @Test
   public void usersNamedInOrganizationPermissions() {
      final Organization organization = organization(EXISTING_ORGANIZATION);
      organization.setPermissions(new Permissions(Set.of(new Permission("user1", Set.of()), new Permission("user2", Set.of())), Set.of(new Permission("group1", Set.of()))));
      final Organization malformed = mock(Organization.class);

      assertThat(UserCleanup.organizationUserIds(organization)).containsExactlyInAnyOrder("user1", "user2");
      assertThat(UserCleanup.organizationUserIds(organization(EXISTING_ORGANIZATION))).isEmpty();
      assertThat(UserCleanup.organizationUserIds(malformed)).isNull();
   }

   @Test
   public void pendingRecordOfGoneUserGetsItsLoginsAndNotificationsRemoved() {
      final ZonedDateTime crashed = now.minusDays(2);
      identities.put("auth0|crashed", new UserCleanupIdentity("auth0|crashed", "5aedf1030b4e0ec3f46502aa", "crashed@example.com", UserCleanupIdentity.State.PENDING, null, crashed, crashed));
      identities.put("auth0|crashed2", new UserCleanupIdentity("auth0|crashed2", "5aedf1030b4e0ec3f46502aa", "crashed@example.com", UserCleanupIdentity.State.PENDING, null, crashed, crashed));
      identities.put("auth0|failed", new UserCleanupIdentity("auth0|failed", "5aedf1030b4e0ec3f46502ab", "failed@example.com", UserCleanupIdentity.State.FAILED, "500", crashed, crashed));

      run();

      verify(userLoginDao, times(1)).deleteUserLogins("5aedf1030b4e0ec3f46502aa", crashed.toInstant());
      verify(userNotificationDao, times(1)).removeUserNotifications("5aedf1030b4e0ec3f46502aa", crashed.toInstant());
      verify(userLoginDao, never()).deleteUserLogins(eq("5aedf1030b4e0ec3f46502ab"), any());
      // nothing is called in Auth0 for them, they stay listed as not attempted
      verify(remover, never()).deleteIdentity(anyString(), any());
      assertThat(identities).containsOnlyKeys("auth0|crashed", "auth0|crashed2", "auth0|failed");
      assertThat(identities.get("auth0|crashed").getState()).isEqualTo(UserCleanupIdentity.State.PENDING);
   }

   @Test
   public void recordsHeldByAnExistingUserAreRemovedAtStart() {
      final User survivor = user("survivor@example.com", now.minusYears(3), EXISTING_ORGANIZATION);
      identities.put("auth0|held", new UserCleanupIdentity("auth0|held", "5aedf1030b4e0ec3f46502aa", "other@example.com", UserCleanupIdentity.State.FAILED, "500", now, now));
      identities.put("auth0|email", new UserCleanupIdentity("auth0|email", "5aedf1030b4e0ec3f46502ab", " Back@Example.com ", UserCleanupIdentity.State.PENDING, null, now, now));
      identities.put("auth0|survivor", new UserCleanupIdentity("auth0|survivor", survivor.getId(), "elsewhere@example.com", UserCleanupIdentity.State.PENDING, null, now, now));
      identities.put("auth0|left", new UserCleanupIdentity("auth0|left", "5aedf1030b4e0ec3f46502ac", "left@example.com", UserCleanupIdentity.State.FAILED, "500", now, now));
      heldAuthIds.add("auth0|held");
      heldEmails.add("back@example.com");

      run();

      assertThat(identities).containsOnlyKeys("auth0|survivor", "auth0|left");
      // the user id exists, so nothing of that user is deleted
      verify(userLoginDao, never()).deleteUserLogins(anyString(), any());
      verify(userNotificationDao, never()).removeUserNotifications(anyString(), any());
   }

   @Test
   public void conditionalDeleteThatRemovesNothingLeavesNoRecord() {
      final User user = candidate("raced@example.com", "auth0|raced");
      doReturn(false).when(userDao).deleteUserWithoutOrganizations(user.getId());

      run();

      assertThat(users).containsKey(user.getId());
      assertThat(identities).isEmpty();
      verify(identityDao).upsert(any());
      assertThat(job.getUsersSkipped()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isZero();
      verify(userLoginDao, never()).deleteUserLogins(anyString(), any());
      verify(remover, never()).deleteIdentity(anyString(), any());
   }

   @Test
   public void userWithoutIdentityIsDeleted() {
      final User user = candidate("noidentity@example.com");

      run();

      assertThat(users).doesNotContainKey(user.getId());
      verify(userLoginDao).deleteUserLogins(user.getId(), clock.instant());
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getUsersWithoutIdentity()).isEqualTo(1);
      assertThat(job.getIdentitiesRemoved()).isZero();
      verify(identityDao, never()).upsert(any());
      verify(remover, never()).deleteIdentity(anyString(), any());
   }

   @Test
   public void identityHeldAgainBeforeTheCallIsNotDeleted() {
      final User user = candidate("back@example.com", "auth0|back", "auth0|other");
      doAnswer(invocation -> {
         users.remove(user.getId());
         heldAuthIds.add("auth0|back");
         return true;
      }).when(userDao).deleteUserWithoutOrganizations(user.getId());

      run();

      verify(remover, never()).deleteIdentity(eq("auth0|back"), any());
      verify(remover).deleteIdentity(eq("auth0|other"), any());
      assertThat(identities).isEmpty();
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getUsersReturned()).isEqualTo(1);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getIdentitiesSkipped()).isZero();
   }

   @Test
   public void emailHeldAgainBeforeTheCallKeepsTheIdentities() {
      final User user = candidate(" Back@Example.com", "auth0|one", "auth0|two");
      doAnswer(invocation -> {
         users.remove(user.getId());
         heldEmails.add("back@example.com");
         return true;
      }).when(userDao).deleteUserWithoutOrganizations(user.getId());

      run();

      verify(remover, never()).deleteIdentity(anyString(), any());
      assertThat(identities).isEmpty();
      assertThat(job.getUsersReturned()).isEqualTo(1);
   }

   @Test
   public void userWhoAppearsDuringRateLimitWaitKeepsTheIdentity() {
      candidate("waiting@example.com", "auth0|waiting");
      when(remover.deleteIdentity(eq("auth0|waiting"), any())).thenAnswer(invocation -> {
         final Auth0WaitHook hook = invocation.getArgument(1);
         heldAuthIds.add("auth0|waiting");
         hook.waiting();
         return hook.mayStillDelete("auth0|waiting") ? Auth0RemovalResult.removed() : Auth0RemovalResult.skipped("in use again");
      });

      run();

      assertThat(identities).isEmpty();
      assertThat(job.getUsersReturned()).isEqualTo(1);
      assertThat(job.getIdentitiesRemoved()).isZero();
      assertThat(job.getIdentitiesSkipped()).isZero();
   }

   @Test
   public void rateLimitWaitThatEndsWellRemovesTheIdentity() {
      candidate("waiting@example.com", "auth0|waiting");
      when(remover.deleteIdentity(eq("auth0|waiting"), any())).thenAnswer(invocation -> {
         final Auth0WaitHook hook = invocation.getArgument(1);
         return hook.mayStillDelete("auth0|waiting") ? Auth0RemovalResult.removed() : Auth0RemovalResult.skipped("in use again");
      });

      run();

      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getUsersReturned()).isZero();
   }

   @Test
   public void progressIsSavedWhileWaitingForAuth0() {
      candidate("waiting@example.com", "auth0|waiting");
      final int[] savesDuringWait = new int[1];
      when(remover.deleteIdentity(eq("auth0|waiting"), any())).thenAnswer(invocation -> {
         final Auth0WaitHook hook = invocation.getArgument(1);
         final int before = savedPhases.size();
         hook.waiting();
         clock.advanceMillis(AdminJobRunner.SAVE_INTERVAL_MILLIS + 1);
         hook.waiting();
         hook.waiting();
         clock.advanceMillis(AdminJobRunner.SAVE_INTERVAL_MILLIS + 1);
         hook.waiting();
         savesDuringWait[0] = savedPhases.size() - before;
         return Auth0RemovalResult.removed();
      });

      run();

      assertThat(savesDuringWait[0]).isEqualTo(2);
   }

   @Test
   public void identityStoredOnlyInTheLegacyFieldIsDeleted() {
      // the model does not carry the legacy field, the ids come from the storage
      final User user = candidate("legacy@example.com");
      authIds.put(user.getId(), Set.of("auth0|legacy"));
      assertThat(user.getAuthIds()).isNullOrEmpty();
      final List<UserCleanupIdentity.State> statesAtDelete = new ArrayList<>();
      doAnswer(invocation -> {
         identities.values().forEach(identity -> statesAtDelete.add(identity.getState()));
         users.remove(user.getId());
         return true;
      }).when(userDao).deleteUserWithoutOrganizations(user.getId());

      run();

      assertThat(statesAtDelete).containsExactly(UserCleanupIdentity.State.PENDING);
      verify(remover).deleteIdentity(eq("auth0|legacy"), any());
      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getUsersWithoutIdentity()).isZero();
   }

   @Test
   public void securityOffSkipsTheIdentities() {
      final User user = candidate("local@example.com", "auth0|one", "auth0|two");
      final Auth0IdentityRemover disabled = Auth0IdentityRemover.forConfiguration(securityOff());

      cleanup(disabled, () -> {
      }).run(job);

      assertThat(users).doesNotContainKey(user.getId());
      assertThat(identities).isEmpty();
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getIdentitiesSkipped()).isEqualTo(2);
      assertThat(job.getIdentitiesRemoved()).isZero();
      assertThat(job.getIdentitiesFailed()).isZero();
      assertThat(job.getUsersReturned()).isZero();
   }

   @Test
   public void fiveConsecutiveFailuresStopTheJob() {
      final List<User> candidates = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
         candidates.add(candidate("gone" + i + "@example.com", "auth0|" + i));
      }
      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.failed("500: Internal error"));

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class).hasMessageContaining("Auth0");

      assertThat(job.getIdentitiesFailed()).isEqualTo(5);
      assertThat(job.getUsersDeleted()).isEqualTo(5);
      assertThat(users).containsKeys(candidates.get(5).getId(), candidates.get(6).getId(), candidates.get(7).getId());
      assertThat(identities).hasSize(5);
      assertThat(identities.values()).allMatch(identity -> identity.getState() == UserCleanupIdentity.State.FAILED);
      verify(remover, times(5)).deleteIdentity(anyString(), any());
   }

   @Test
   public void successResetsTheFailures() {
      for (int i = 0; i < 6; i++) {
         candidate("gone" + i + "@example.com", "auth0|" + i);
      }
      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.failed("500: Internal error"));
      when(remover.deleteIdentity(eq("auth0|4"), any())).thenReturn(Auth0RemovalResult.removed());

      run();

      assertThat(job.getIdentitiesFailed()).isEqualTo(5);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isEqualTo(6);
   }

   @Test
   public void rateLimitedFailuresDoNotStopTheJob() {
      for (int i = 0; i < 7; i++) {
         candidate("gone" + i + "@example.com", "auth0|" + i);
      }
      // two in a row, a removed one in between, then two in a row again
      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.rateLimited("429: Too many requests, the wait is too long"));
      when(remover.deleteIdentity(eq("auth0|2"), any())).thenReturn(Auth0RemovalResult.removed());
      when(remover.deleteIdentity(eq("auth0|5"), any())).thenReturn(Auth0RemovalResult.removed());
      when(remover.deleteIdentity(eq("auth0|6"), any())).thenReturn(Auth0RemovalResult.removed());

      run();

      assertThat(job.getIdentitiesFailed()).isEqualTo(4);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(3);
      assertThat(job.getUsersDeleted()).isEqualTo(7);
      assertThat(identities).hasSize(4);
      assertThat(identities.values()).allMatch(identity -> identity.getState() == UserCleanupIdentity.State.FAILED);
   }

   @Test
   public void threeRateLimitedFailuresInARowStopTheJob() {
      final List<User> candidates = new ArrayList<>();
      for (int i = 0; i < 7; i++) {
         candidates.add(candidate("gone" + i + "@example.com", "auth0|" + i));
      }
      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.rateLimited("429: Too many requests, the wait is too long"));
      when(remover.deleteIdentity(eq("auth0|0"), any())).thenReturn(Auth0RemovalResult.removed());

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class)
                                   .hasMessageStartingWith("Auth0 keeps limiting the rate of requests, the cleanup was stopped.");

      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getIdentitiesFailed()).isEqualTo(3);
      assertThat(job.getUsersDeleted()).isEqualTo(4);
      // the rest stays in the database
      assertThat(users).containsKeys(candidates.get(4).getId(), candidates.get(5).getId(), candidates.get(6).getId());
      assertThat(identities).hasSize(3);
      assertThat(identities.values()).allMatch(identity -> identity.getState() == UserCleanupIdentity.State.FAILED);
      verify(remover, times(4)).deleteIdentity(anyString(), any());
   }

   @Test
   public void otherFailureDoesNotResetTheRateLimitedFailures() {
      for (int i = 0; i < 6; i++) {
         candidate("gone" + i + "@example.com", "auth0|" + i);
      }
      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.rateLimited("429"));
      when(remover.deleteIdentity(eq("auth0|1"), any())).thenReturn(Auth0RemovalResult.failed("500: Internal error"));

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class).hasMessageContaining("limiting the rate");

      assertThat(job.getIdentitiesFailed()).isEqualTo(4);
      assertThat(job.getUsersDeleted()).isEqualTo(4);
   }

   @Test
   public void identityRemovedInAuth0IsCountedEvenWhenItsRecordCannotBeRemoved() {
      for (int i = 0; i < 6; i++) {
         candidate("gone" + i + "@example.com", "auth0|" + i);
      }
      when(identityDao.remove(anyString())).thenThrow(new IllegalStateException("storage down"));

      run();

      assertThat(job.getUsersDeleted()).isEqualTo(6);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(6);
      assertThat(job.getIdentitiesFailed()).isZero();
      assertThat(job.getFailed()).isZero();
      // the records stay as they were stored, the identities are gone
      assertThat(identities).hasSize(6);
      assertThat(identities.values()).allMatch(identity -> identity.getState() == UserCleanupIdentity.State.PENDING);
      verify(identityDao, never()).markFailed(anyString(), any());
   }

   @Test
   public void recordThatCouldNotBeRemovedDoesNotCountTowardsStopping() {
      for (int i = 0; i < 6; i++) {
         candidate("gone" + i + "@example.com", "auth0|" + i);
      }
      // four failures, then an identity that is removed although its record is not, then one more failure
      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.failed("500: Internal error"));
      when(remover.deleteIdentity(eq("auth0|4"), any())).thenReturn(Auth0RemovalResult.removed());
      when(identityDao.remove("auth0|4")).thenThrow(new IllegalStateException("storage down"));

      run();

      assertThat(job.getIdentitiesFailed()).isEqualTo(5);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isEqualTo(6);
   }

   @Test
   public void rateLimitedFailureDoesNotResetTheFailures() {
      for (int i = 0; i < 7; i++) {
         candidate("gone" + i + "@example.com", "auth0|" + i);
      }
      when(remover.deleteIdentity(anyString(), any())).thenReturn(Auth0RemovalResult.failed("500: Internal error"));
      when(remover.deleteIdentity(eq("auth0|2"), any())).thenReturn(Auth0RemovalResult.rateLimited("429"));

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class);

      assertThat(job.getIdentitiesFailed()).isEqualTo(6);
      assertThat(job.getUsersDeleted()).isEqualTo(6);
   }

   @Test
   public void failedPrecheckEndsTheJobBeforeAnythingIsChanged() throws Exception {
      candidate("gone@example.com", "auth0|one");
      doThrow(new Auth0PrecheckException("The client lacks the permission delete:users.")).when(remover).precheck();

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class).hasMessage("The client lacks the permission delete:users.");

      verifyNothingChanged();
      verifyNoInteractions(userDao, organizationDao, identityDao);
      assertThat(inputsRead).isZero();
   }

   @Test
   public void callsForOneUserAreInOrder() throws Exception {
      final User user = candidate("gone@example.com", "auth0|one");

      run();

      final InOrder order = inOrder(remover, userDao, identityDao, userLoginDao, userNotificationDao);
      order.verify(remover).precheck();
      order.verify(userDao).removeOrganizationsAndConvertLegacy(any());
      order.verify(userDao).getUserAuthIds(user.getId());
      order.verify(identityDao).upsert(any());
      order.verify(userDao).deleteUserWithoutOrganizations(user.getId());
      order.verify(userLoginDao).deleteUserLogins(eq(user.getId()), any());
      order.verify(userNotificationDao).removeUserNotifications(eq(user.getId()), any());
      order.verify(userDao).existsUserWithAuthId("auth0|one");
      order.verify(remover).deleteIdentity(eq("auth0|one"), any());
      order.verify(identityDao).remove("auth0|one");
   }

   @Test
   public void exceptionWhileDeletingOneUserIsCountedAndTheLoopContinues() {
      final User broken = candidate("broken@example.com", "auth0|broken");
      final User fine = candidate("fine@example.com", "auth0|fine");
      doThrow(new IllegalStateException("storage down")).when(userDao).deleteUserWithoutOrganizations(broken.getId());

      run();

      assertThat(job.getFailed()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(users).containsKey(broken.getId()).doesNotContainKey(fine.getId());
      // it is not known whether the user was deleted, the record stays until the next start
      assertThat(identities).containsOnlyKeys("auth0|broken");
      assertThat(identities.get("auth0|broken").getState()).isEqualTo(UserCleanupIdentity.State.PENDING);
      verify(remover, never()).deleteIdentity(eq("auth0|broken"), any());
      verify(remover).deleteIdentity(eq("auth0|fine"), any());
   }

   @Test
   public void exceptionBeforeTheDeleteLeavesNoRecord() {
      final User broken = candidate("broken@example.com", "auth0|a", "auth0|b");
      final int[] stored = new int[1];
      doAnswer(invocation -> {
         if (stored[0]++ > 0) {
            throw new IllegalStateException("storage down");
         }
         final UserCleanupIdentity identity = invocation.getArgument(0);
         identities.put(identity.getAuthId(), identity);
         return identity;
      }).when(identityDao).upsert(any());

      run();

      assertThat(job.getFailed()).isEqualTo(1);
      assertThat(users).containsKey(broken.getId());
      assertThat(identities).isEmpty();
      verify(userDao, never()).deleteUserWithoutOrganizations(anyString());
   }

   @Test
   public void identityIsNotDeletedWhenTheLoginsCouldNotBeDeleted() {
      final User user = candidate("gone@example.com", "auth0|one");
      when(userLoginDao.deleteUserLogins(eq(user.getId()), any())).thenThrow(new IllegalStateException("storage down"));

      run();

      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getFailed()).isEqualTo(1);
      verify(remover, never()).deleteIdentity(anyString(), any());
      assertThat(identities.get("auth0|one").getState()).isEqualTo(UserCleanupIdentity.State.PENDING);
   }

   @Test
   public void exceptionFromTheRemoverIsAFailedIdentity() {
      candidate("gone@example.com", "auth0|one", "auth0|two");
      when(remover.deleteIdentity(eq("auth0|one"), any())).thenThrow(new IllegalStateException("hook failed"));

      run();

      assertThat(job.getIdentitiesFailed()).isEqualTo(1);
      assertThat(job.getIdentitiesRemoved()).isEqualTo(1);
      assertThat(job.getFailed()).isZero();
      assertThat(identities).containsOnlyKeys("auth0|one");
      assertThat(identities.get("auth0|one").getState()).isEqualTo(UserCleanupIdentity.State.FAILED);
      assertThat(identities.get("auth0|one").getError()).contains("hook failed");
   }

   @Test
   public void exceptionsFromTheRemoverStopTheJobAsWell() {
      for (int i = 0; i < 7; i++) {
         candidate("gone" + i + "@example.com", "auth0|" + i);
      }
      when(remover.deleteIdentity(anyString(), any())).thenThrow(new IllegalStateException("broken"));

      assertThatThrownBy(this::run).isInstanceOf(IllegalStateException.class).hasMessageContaining("Auth0");

      assertThat(job.getUsersDeleted()).isEqualTo(5);
   }

   private void run() {
      run(() -> {
      });
   }

   /**
    * @param afterSelection
    *       what happens in the storage between the selection and the deleting
    */
   private void run(final Runnable afterSelection) {
      cleanup(afterSelection).run(job);
   }

   private UserCleanup cleanup(final Runnable afterSelection) {
      return cleanup(remover, afterSelection);
   }

   private UserCleanup cleanup(final Auth0IdentityRemover identityRemover, final Runnable afterSelection) {
      return new UserCleanup(userDao, userLoginDao, userNotificationDao, identityDao, organizationDao, identityRemover, this::inputs, rules(), clock, saved -> {
         savedPhases.add(saved.getPhase());
         if (saved.getPhase() == AdminJob.Phase.DELETING_USERS && savedPhases.indexOf(AdminJob.Phase.DELETING_USERS) == savedPhases.size() - 1) {
            afterSelection.run();
         }
      });
   }

   private UserCleanup.Inputs inputs() {
      inputsRead++;
      final Set<String> organizationIds = new HashSet<>();
      organizationDao.getAllOrganizations().forEach(organization -> organizationIds.add(organization.getId()));
      return new UserCleanup.Inputs(new ArrayList<>(users.values()), organizationIds, new HashSet<>(members), dataComplete, new HashMap<>(lastLogins));
   }

   private Rules rules() {
      return Rules.of(12, List.of("admin@example.com"), List.of(), List.of());
   }

   private void verifyNothingChanged() {
      verify(userDao, never()).removeOrganizationsAndConvertLegacy(any());
      verify(userDao, never()).deleteUserWithoutOrganizations(anyString());
      verify(identityDao, never()).remove(anyString());
      verify(identityDao, never()).upsert(any());
      verify(userLoginDao, never()).deleteUserLogins(anyString(), any());
      verify(userNotificationDao, never()).removeUserNotifications(anyString(), any());
      verify(remover, never()).deleteIdentity(anyString(), any());
      assertThat(savedPhases).isEmpty();
   }

   /** a user without an organization who was created and logged in long ago */
   private User candidate(final String email, final String... identities) {
      final User user = user(email, now.minusYears(3));
      lastLogins.put(user.getId(), now.minusYears(2));
      authIds.put(user.getId(), new HashSet<>(Set.of(identities)));
      return user;
   }

   private User user(final String email, final ZonedDateTime createdAt, final String... organizationIds) {
      final String id = new ObjectId(Date.from(createdAt.toInstant())).toHexString();
      final User user = new User(id, email, email, new HashSet<>(Set.of(organizationIds)));
      users.put(id, user);
      return user;
   }

   private static Organization organization(final String id) {
      final Organization organization = new Organization();
      organization.setId(id);
      organization.setPermissions(new Permissions());
      return organization;
   }

   private static Auth0RemoverConfiguration securityOff() {
      return new Auth0RemoverConfiguration(null, null, null, true, false);
   }

   private static final class MutableClock extends Clock {

      private Instant instant;

      private MutableClock(final Instant instant) {
         this.instant = instant;
      }

      private void advanceMillis(final long millis) {
         instant = instant.plusMillis(millis);
      }

      @Override
      public ZoneId getZone() {
         return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(final ZoneId zone) {
         return this;
      }

      @Override
      public Instant instant() {
         return instant;
      }
   }
}
