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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.lumeer.api.model.Group;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.User;
import io.lumeer.storage.api.dao.GroupDao;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.dao.UserLoginDao;
import io.lumeer.storage.api.dao.context.DaoContextSnapshot;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

public class AdminJobRunnerTest {

   // the tests of failures would fill the build log with stack traces
   private static final Logger TESTED_LOG = Logger.getLogger(AdminJobRunner.class.getName());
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

   private static final String ORGANIZATION1 = "5aedf1030b4e0ec3f46502d1";
   private static final String ORGANIZATION2 = "5aedf1030b4e0ec3f46502d2";

   private final DaoContextSnapshot systemDao = mock(DaoContextSnapshot.class);
   private final UserDao userDao = mock(UserDao.class);
   private final UserLoginDao userLoginDao = mock(UserLoginDao.class);
   private final OrganizationDao organizationDao = mock(OrganizationDao.class);

   private final List<User> users = List.of(new User("somebody@example.com"));
   private final Map<String, ZonedDateTime> lastLogins = Map.of("user1", ZonedDateTime.now());
   private final Map<String, GroupDao> groupDaos = new HashMap<>();

   private final Organization organization1 = organization(ORGANIZATION1, "user1");
   private final Organization organization2 = organization(ORGANIZATION2);

   @BeforeEach
   public void prepareStorage() {
      when(systemDao.getUserDao()).thenReturn(userDao);
      when(systemDao.getUserLoginDao()).thenReturn(userLoginDao);
      when(systemDao.getOrganizationDao()).thenReturn(organizationDao);
      when(userDao.getAllUsers()).thenReturn(users);
      when(userLoginDao.getUsersLastLogins()).thenReturn(lastLogins);
      when(organizationDao.getAllOrganizations()).thenReturn(List.of(organization1, organization2));

      groupDaos.put(ORGANIZATION1, groupDao(ORGANIZATION1, new Group("Team", Arrays.asList("user2", null)), new Group("Empty team", (List<String>) null)));
      groupDaos.put(ORGANIZATION2, groupDao(ORGANIZATION2, new Group("Other team", List.of("user3", "user2"))));
   }

   @Test
   public void membersAreTheUsersInPermissionsAndInTeams() {
      final UserCleanup.Inputs inputs = collect();

      assertThat(inputs.isDataComplete()).isTrue();
      assertThat(inputs.getUsers()).isSameAs(users);
      assertThat(inputs.getLastLogins()).isSameAs(lastLogins);
      assertThat(inputs.getExistingOrganizationIds()).containsExactlyInAnyOrder(ORGANIZATION1, ORGANIZATION2);
      // the teams are not named in the permissions of their organization, their members count anyway
      assertThat(inputs.getMemberUserIds()).containsExactlyInAnyOrder("user1", "user2", "user3");
   }

   @Test
   public void teamsThatCannotBeReadMakeTheDataIncomplete() {
      when(groupDaos.get(ORGANIZATION2).getAllGroups(ORGANIZATION2)).thenThrow(new IllegalStateException("storage down"));

      final UserCleanup.Inputs inputs = collect();

      assertThat(inputs.isDataComplete()).isFalse();
      // the organization exists all the same and the others are read
      assertThat(inputs.getExistingOrganizationIds()).containsExactlyInAnyOrder(ORGANIZATION1, ORGANIZATION2);
      assertThat(inputs.getMemberUserIds()).containsExactlyInAnyOrder("user1", "user2");
   }

   @Test
   public void storageOfAnOrganizationThatCannotBeOpenedMakesTheDataIncomplete() {
      groupDaos.remove(ORGANIZATION1);

      final UserCleanup.Inputs inputs = collect();

      assertThat(inputs.isDataComplete()).isFalse();
      assertThat(inputs.getExistingOrganizationIds()).containsExactlyInAnyOrder(ORGANIZATION1, ORGANIZATION2);
      assertThat(inputs.getMemberUserIds()).containsExactlyInAnyOrder("user1", "user2", "user3");
   }

   @Test
   public void organizationWithoutPermissionsMakesTheDataIncomplete() {
      final Organization malformed = mock(Organization.class);
      when(malformed.getId()).thenReturn(ORGANIZATION2);
      when(organizationDao.getAllOrganizations()).thenReturn(List.of(organization1, malformed));

      final UserCleanup.Inputs inputs = collect();

      assertThat(inputs.isDataComplete()).isFalse();
      assertThat(inputs.getExistingOrganizationIds()).containsExactlyInAnyOrder(ORGANIZATION1, ORGANIZATION2);
      assertThat(inputs.getMemberUserIds()).containsExactlyInAnyOrder("user1", "user2");
   }

   private UserCleanup.Inputs collect() {
      return AdminJobRunner.collectUsersCleanupInputs(systemDao, organization -> {
         final GroupDao groupDao = groupDaos.get(organization.getId());
         if (groupDao == null) {
            throw new IllegalStateException("no connection");
         }
         return groupDao;
      });
   }

   private static GroupDao groupDao(final String organizationId, final Group... groups) {
      final GroupDao groupDao = mock(GroupDao.class);
      when(groupDao.getAllGroups(organizationId)).thenReturn(List.of(groups));
      return groupDao;
   }

   private static Organization organization(final String id, final String... userIds) {
      final Organization organization = new Organization();
      organization.setId(id);
      final Permissions permissions = new Permissions();
      for (final String userId : userIds) {
         permissions.updateUserPermissions(new Permission(userId, Organization.ROLES));
      }
      organization.setPermissions(permissions);
      return organization;
   }
}
