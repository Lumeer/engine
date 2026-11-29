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

import io.lumeer.api.model.User;
import io.lumeer.engine.IntegrationTestBase;
import io.lumeer.storage.api.dao.UserDao;

import org.jboss.arquillian.junit5.ArquillianExtension;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.HashSet;
import java.util.Set;
import jakarta.inject.Inject;

/**
 * An Auth0 identity can take over an existing Lumeer user, or change its email, only with an email verified by the identity provider.
 */
@ExtendWith(ArquillianExtension.class)
public class AuthenticatedUserIT extends IntegrationTestBase {

   private static final String VICTIM_EMAIL = "victim@lumeer.io";
   private static final String ATTACKER_EMAIL = "attacker@lumeer.io";
   private static final String NEW_EMAIL = "new@lumeer.io";
   private static final String AUTH_ID = "auth0|new-identity";
   private static final String ATTACKER_AUTH_ID = "auth0|attacker";

   @Inject
   private AuthenticatedUser authenticatedUser;

   @Inject
   private PermissionsChecker permissionsChecker;

   @Inject
   private UserDao userDao;

   @AfterEach
   public void logout() {
      authenticatedUser.setAuthUserInfo(new AuthenticatedUser.AuthUserInfo());
   }

   @Test
   public void unverifiedIdentityCannotTakeOverExistingUser() {
      final User victim = userDao.createUser(new User(VICTIM_EMAIL));

      login(AUTH_ID, VICTIM_EMAIL, false);
      assertThatThrownBy(() -> authenticatedUser.checkUser(true)).isInstanceOf(UnverifiedEmailException.class);

      assertThat(userDao.getUserById(victim.getId()).getAuthIds()).doesNotContain(AUTH_ID);
      assertThat(userDao.getUserByAuthId(AUTH_ID)).isNull();
   }

   @Test
   public void verifiedIdentityIsLinkedToExistingUser() {
      final User invited = userDao.createUser(new User(VICTIM_EMAIL));

      login(AUTH_ID, VICTIM_EMAIL, true);
      authenticatedUser.checkUser(true);

      assertThat(userDao.getUserById(invited.getId()).getAuthIds()).contains(AUTH_ID);
      assertThat(authenticatedUser.getCurrentUserId()).isEqualTo(invited.getId());
   }

   @Test
   public void verifiedOwnerRemovesIdentityOfUnverifiedSquatter() {
      login(ATTACKER_AUTH_ID, VICTIM_EMAIL, false);
      authenticatedUser.checkUser(true);
      final User squatted = userDao.getUserByAuthId(ATTACKER_AUTH_ID);

      login(AUTH_ID, VICTIM_EMAIL, true);
      authenticatedUser.checkUser(true);

      assertThat(userDao.getUserById(squatted.getId()).getAuthIds()).containsExactly(AUTH_ID);
      assertThat(userDao.getUserByAuthId(ATTACKER_AUTH_ID)).isNull();

      login(ATTACKER_AUTH_ID, VICTIM_EMAIL, false);
      assertThatThrownBy(() -> authenticatedUser.checkUser(true)).isInstanceOf(UnverifiedEmailException.class);
   }

   @Test
   public void verifiedIdentityKeepsOtherIdentitiesOfVerifiedUser() {
      final User user = createUserWithAuthId(VICTIM_EMAIL, ATTACKER_AUTH_ID, true);

      login(AUTH_ID, VICTIM_EMAIL, true);
      authenticatedUser.checkUser(true);

      assertThat(userDao.getUserById(user.getId()).getAuthIds()).containsExactlyInAnyOrder(AUTH_ID, ATTACKER_AUTH_ID);
   }

   @Test
   public void unverifiedIdentityWithNewEmailCreatesNewUser() {
      login(AUTH_ID, NEW_EMAIL, false);
      authenticatedUser.checkUser(true);

      final User created = userDao.getUserByAuthId(AUTH_ID);
      assertThat(created.getEmail()).isEqualTo(NEW_EMAIL);
      assertThat(created.isEmailVerified()).isFalse();
   }

   @Test
   public void unverifiedEmailChangeIsIgnored() {
      final User attacker = createUserWithAuthId(ATTACKER_EMAIL, ATTACKER_AUTH_ID, true);
      final User victim = userDao.createUser(new User(VICTIM_EMAIL));

      login(ATTACKER_AUTH_ID, VICTIM_EMAIL, false);
      authenticatedUser.checkUser(true);

      assertThat(userDao.getUserById(attacker.getId()).getEmail()).isEqualTo(ATTACKER_EMAIL);
      assertThat(userDao.getUserById(attacker.getId()).isEmailVerified()).isTrue();
      assertThat(authenticatedUser.getUserEmail()).isEqualTo(ATTACKER_EMAIL);
      assertThat(authenticatedUser.getCurrentUserId()).isEqualTo(attacker.getId()).isNotEqualTo(victim.getId());
   }

   @Test
   public void verifiedEmailChangeIsApplied() {
      final User user = createUserWithAuthId(ATTACKER_EMAIL, ATTACKER_AUTH_ID, true);

      login(ATTACKER_AUTH_ID, NEW_EMAIL, true);
      authenticatedUser.checkUser(true);

      assertThat(userDao.getUserById(user.getId()).getEmail()).isEqualTo(NEW_EMAIL);
      assertThat(authenticatedUser.getCurrentUserId()).isEqualTo(user.getId());
   }

   @Test
   public void emailOfAnotherUserIsNotTaken() {
      final User user = createUserWithAuthId(ATTACKER_EMAIL, ATTACKER_AUTH_ID, true);
      final User other = userDao.createUser(new User(VICTIM_EMAIL));

      login(ATTACKER_AUTH_ID, VICTIM_EMAIL, true);
      authenticatedUser.checkUser(true);

      assertThat(userDao.getUserById(user.getId()).getEmail()).isEqualTo(ATTACKER_EMAIL);
      assertThat(authenticatedUser.getCurrentUserId()).isEqualTo(user.getId()).isNotEqualTo(other.getId());
   }

   @Test
   public void systemPermissionRequiresVerifiedEmail() {
      // AuthenticatedUser.DEFAULT_EMAIL is listed in admin_user_emails of the CI properties
      login(AUTH_ID, AuthenticatedUser.DEFAULT_EMAIL, false);
      authenticatedUser.checkUser(true);
      assertThat(permissionsChecker.hasSystemPermission()).isFalse();

      login(AUTH_ID, AuthenticatedUser.DEFAULT_EMAIL, true);
      authenticatedUser.checkUser(false);
      assertThat(permissionsChecker.hasSystemPermission()).isTrue();
   }

   private void login(final String authId, final String email, final boolean emailVerified) {
      final AuthenticatedUser.AuthUserInfo authUserInfo = new AuthenticatedUser.AuthUserInfo();
      authUserInfo.user = new User(email);
      authUserInfo.user.setAuthIds(new HashSet<>(Set.of(authId)));
      authUserInfo.user.setEmailVerified(emailVerified);
      authUserInfo.lastUpdated = System.currentTimeMillis();
      authenticatedUser.setAuthUserInfo(authUserInfo);
   }

   private User createUserWithAuthId(final String email, final String authId, final boolean emailVerified) {
      final User user = new User(email);
      user.setAuthIds(new HashSet<>(Set.of(authId)));
      user.setEmailVerified(emailVerified);
      return userDao.createUser(user);
   }
}
