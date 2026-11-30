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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.User;
import io.lumeer.core.cache.UserCache;
import io.lumeer.storage.api.dao.UserDao;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

/**
 * Identity of the requests that come without any login to the routes with public content.
 */
public class AuthenticatedUserTest {

   private AuthenticatedUser authenticatedUser;
   private RequestDataKeeper requestDataKeeper;
   private UserDao userDao;
   private UserCache userCache;

   @BeforeEach
   public void setUp() throws Exception {
      authenticatedUser = new AuthenticatedUser();
      requestDataKeeper = new RequestDataKeeper();
      userDao = mock(UserDao.class);
      userCache = mock(UserCache.class);
      set("requestDataKeeper", requestDataKeeper);
      set("userDao", userDao);
      set("userCache", userCache);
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

   private void set(final String name, final Object value) throws Exception {
      final Field field = AuthenticatedUser.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(authenticatedUser, value);
   }
}
