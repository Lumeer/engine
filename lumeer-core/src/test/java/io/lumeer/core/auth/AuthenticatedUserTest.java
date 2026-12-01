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
package io.lumeer.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.User;
import io.lumeer.core.WorkspaceKeeper;
import io.lumeer.core.cache.UserCache;
import io.lumeer.core.facade.EventLogFacade;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.dao.UserLoginDao;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Identity of the requests that come without any login to the routes with public content, and the Lumeer user of an
 * identity that logged in.
 */
public class AuthenticatedUserTest {

   private AuthenticatedUser authenticatedUser;
   private RequestDataKeeper requestDataKeeper;
   private UserDao userDao;
   private UserCache userCache;
   private OrganizationDao organizationDao;
   private UserLoginDao userLoginDao;
   private WorkspaceKeeper selectedWorkspace;

   // what the mocked DAOs keep
   private final List<User> storedUsers = new ArrayList<>();
   private final List<Organization> storedOrganizations = new ArrayList<>();
   private int userIds = 0;

   @BeforeEach
   public void setUp() throws Exception {
      authenticatedUser = new AuthenticatedUser();
      requestDataKeeper = new RequestDataKeeper();
      userDao = mock(UserDao.class);
      userCache = mock(UserCache.class);
      set("requestDataKeeper", requestDataKeeper);
      set("userDao", userDao);
      set("userCache", userCache);

      organizationDao = mock(OrganizationDao.class);
      userLoginDao = mock(UserLoginDao.class);
      selectedWorkspace = mock(WorkspaceKeeper.class);
      set("organizationDao", organizationDao);
      set("userLoginDao", userLoginDao);
      set("selectedWorkspace", selectedWorkspace);
      set("eventLogFacade", mock(EventLogFacade.class));
   }

   @Test
   public void guestIsNotStoredAndHasNoIdentityOfTheSession() {
      final User sessionUser = new User("5f0000000000000000000001", "Somebody", "somebody@lumeer.io", null);
      sessionUser.setEmailVerified(true);
      authenticatedUser.getAuthUserInfo().user = sessionUser;
      requestDataKeeper.markGuest();

      final User guest = authenticatedUser.getCurrentUser();

      assertThat(guest.getId()).isEqualTo(AuthenticatedUser.GUEST_USER_ID);
      assertThat(authenticatedUser.getCurrentUserId()).isEqualTo(AuthenticatedUser.GUEST_USER_ID);
      assertThat(guest.getEmail()).isEmpty();
      assertThat(guest.getOrganizations()).isEmpty();
      assertThat(authenticatedUser.getUserEmail()).isEmpty();
      assertThat(authenticatedUser.getUserName()).isEqualTo(AuthenticatedUser.GUEST_USER_NAME);
      assertThat(authenticatedUser.getUserEmailVerified()).isFalse();
      assertThat(authenticatedUser.hasVerifiedEmail()).isFalse();
      verifyNoInteractions(userDao, userCache);
   }

   @Test
   public void guestIsNotTheDefaultUser() {
      requestDataKeeper.markGuest();

      assertThat(authenticatedUser.getCurrentUser().getEmail()).isNotEqualTo(AuthenticatedUser.DEFAULT_EMAIL);
      assertThat(authenticatedUser.getUserEmail()).isNotEqualTo(AuthenticatedUser.DEFAULT_EMAIL);
      verify(userDao, never()).getUserByEmail(anyString());
      verify(userDao, never()).createUser(any());
   }

   @Test
   public void requestWithoutLoginIsTheDefaultUserElsewhere() {
      final User defaultUser = new User(AuthenticatedUser.DEFAULT_EMAIL);
      when(userDao.getUserByEmail(AuthenticatedUser.DEFAULT_EMAIL)).thenReturn(defaultUser);
      when(userCache.getUser(AuthenticatedUser.DEFAULT_EMAIL)).thenReturn(defaultUser);

      assertThat(authenticatedUser.isGuest()).isFalse();
      assertThat(authenticatedUser.getCurrentUser()).isSameAs(defaultUser);
      assertThat(authenticatedUser.getUserEmail()).isEqualTo(AuthenticatedUser.DEFAULT_EMAIL);
   }

   @Test
   public void unknownIdentityGetsNewUser() {
      storeUsersAndOrganizations();

      login("auth0|newcomer", "Newcomer@Example.com", true);

      assertThat(storedUsers).hasSize(1);
      final User user = storedUsers.get(0);
      assertThat(user.getEmail()).isEqualTo("newcomer@example.com");
      assertThat(user.getAuthIds()).containsExactly("auth0|newcomer");
      assertThat(user.getName()).isEqualTo("Somebody");
      assertThat(user.isEmailVerified()).isTrue();

      // a demo organization was created for the user
      assertThat(storedOrganizations).hasSize(1);
      final Organization organization = storedOrganizations.get(0);
      assertThat(organization.getPermissions().getUserPermissions()).extracting(Permission::getId).containsExactly(user.getId());
      assertThat(user.getOrganizations()).containsExactly(organization.getId());
      verify(selectedWorkspace).setOrganizationId(organization.getId());

      verify(userDao).updateUser(user.getId(), user);
      verify(userLoginDao).userLoggedIn(user.getId());
      assertThat(authenticatedUser.getUserEmail()).isEqualTo("newcomer@example.com");
   }

   @Test
   public void unknownIdentityWithUnverifiedEmailGetsNewUser() {
      storeUsersAndOrganizations();

      login("auth0|newcomer", "newcomer@example.com", false);

      assertThat(storedUsers).hasSize(1);
      final User user = storedUsers.get(0);
      assertThat(user.getEmail()).isEqualTo("newcomer@example.com");
      assertThat(user.getAuthIds()).containsExactly("auth0|newcomer");
      assertThat(user.isEmailVerified()).isFalse();
      assertThat(storedOrganizations).hasSize(1);
      assertThat(user.getOrganizations()).containsExactly(storedOrganizations.get(0).getId());
      verify(userLoginDao).userLoggedIn(user.getId());
   }

   @Test
   public void knownIdentityKeepsItsUser() {
      storeUsersAndOrganizations();
      login("auth0|regular", "regular@example.com", true);
      final User user = storedUsers.get(0);

      login("auth0|regular", "regular@example.com", true);

      assertThat(storedUsers).containsExactly(user);
      assertThat(storedOrganizations).hasSize(1);
      verify(userDao, times(1)).createUser(any());
   }

   @Test
   public void unverifiedIdentityIsRefusedWhileTheUserExists() {
      storeUsersAndOrganizations();
      login("auth0|regular", "regular@example.com", true);

      assertThatThrownBy(() -> login("auth0|somebody-else", "regular@example.com", false)).isInstanceOf(UnverifiedEmailException.class);

      assertThat(storedUsers).hasSize(1);
      assertThat(storedUsers.get(0).getAuthIds()).containsExactly("auth0|regular");
   }

   @Test
   public void deletedUserWithRecreatedIdentityGetsNewUser() {
      storeUsersAndOrganizations();
      login("auth0|first-identity", "returning@example.com", true);
      final User deleted = storedUsers.get(0);
      final Organization deletedOrganization = storedOrganizations.get(0);

      // the cleanup deleted the user in Lumeer and in Auth0, the person signed up again and has a new identity with the same email
      storedUsers.clear();
      login("auth0|second-identity", "returning@example.com", false);

      assertThat(storedUsers).hasSize(1);
      final User user = storedUsers.get(0);
      assertThat(user.getId()).isNotEqualTo(deleted.getId());
      assertThat(user.getEmail()).isEqualTo("returning@example.com");
      assertThat(user.getAuthIds()).containsExactly("auth0|second-identity");
      assertThat(storedOrganizations).hasSize(2);
      assertThat(user.getOrganizations()).containsExactly(storedOrganizations.get(1).getId()).doesNotContain(deletedOrganization.getId());
      verify(userLoginDao).userLoggedIn(user.getId());
   }

   @Test
   public void deletedUserWithKeptIdentityGetsNewUser() {
      storeUsersAndOrganizations();
      login("auth0|kept-identity", "returning@example.com", true);
      final User deleted = storedUsers.get(0);
      final Organization deletedOrganization = storedOrganizations.get(0);

      // the cleanup deleted the user in Lumeer but not in Auth0, the person logs in with the old identity
      storedUsers.clear();
      login("auth0|kept-identity", "returning@example.com", true);

      assertThat(storedUsers).hasSize(1);
      final User user = storedUsers.get(0);
      assertThat(user.getId()).isNotEqualTo(deleted.getId());
      assertThat(user.getEmail()).isEqualTo("returning@example.com");
      assertThat(user.getAuthIds()).containsExactly("auth0|kept-identity");
      assertThat(storedOrganizations).hasSize(2);
      assertThat(user.getOrganizations()).containsExactly(storedOrganizations.get(1).getId()).doesNotContain(deletedOrganization.getId());
      verify(userLoginDao).userLoggedIn(user.getId());
   }

   /**
    * Logs in the way {@link Auth0Filter} does with the user info of a new access token.
    */
   private void login(final String authId, final String email, final boolean emailVerified) {
      final User identity = new User(email);
      identity.setAuthIds(new HashSet<>(Set.of(authId)));
      identity.setName("Somebody");
      identity.setEmailVerified(emailVerified);

      final AuthenticatedUser.AuthUserInfo authUserInfo = new AuthenticatedUser.AuthUserInfo();
      authUserInfo.user = identity;
      authenticatedUser.setAuthUserInfo(authUserInfo);
      authenticatedUser.checkUser(true);
   }

   private void storeUsersAndOrganizations() {
      when(userDao.getUserByAuthId(anyString())).thenAnswer(invocation ->
            storedUsers.stream().filter(user -> user.getAuthIds() != null && user.getAuthIds().contains(invocation.<String>getArgument(0))).findFirst().orElse(null));
      when(userDao.getUserByEmail(anyString())).thenAnswer(invocation ->
            storedUsers.stream().filter(user -> user.getEmail().equalsIgnoreCase(invocation.getArgument(0))).findFirst().orElse(null));
      when(userDao.createUser(any())).thenAnswer(invocation -> {
         final User user = invocation.getArgument(0);
         user.setId(String.format("5f00000000000000000001%02d", userIds++));
         storedUsers.add(user);
         return user;
      });
      when(organizationDao.createOrganization(any())).thenAnswer(invocation -> {
         final Organization organization = invocation.getArgument(0);
         organization.setId(String.format("5f00000000000000000002%02d", storedOrganizations.size()));
         storedOrganizations.add(organization);
         return organization;
      });
   }

   private void set(final String name, final Object value) throws Exception {
      final Field field = AuthenticatedUser.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(authenticatedUser, value);
   }
}
