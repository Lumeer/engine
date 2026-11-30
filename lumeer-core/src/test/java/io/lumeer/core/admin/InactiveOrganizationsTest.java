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

import io.lumeer.api.model.Group;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.OrganizationLoginsInfo;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.Role;
import io.lumeer.api.model.RoleType;
import io.lumeer.api.model.User;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

public class InactiveOrganizationsTest {

   private static final Set<Role> READ = Set.of(new Role(RoleType.Read));
   private static final Set<Role> NO_READ = Set.of(new Role(RoleType.UserConfig));

   private final Map<String, User> users = new HashMap<>();
   private final Map<String, ZonedDateTime> lastLogins = new HashMap<>();
   private final ZonedDateTime now = ZonedDateTime.now();

   private Organization organization;

   @BeforeEach
   public void createOrganization() {
      organization = new Organization();
      organization.setId("o1");
      organization.setCode("ORG");
      organization.setPermissions(new Permissions());

      user("reader", now.minusMonths(20));
      user("recent", now.minusDays(3));
      user("noRole", now.minusDays(1));
      user("stranger", now.minusDays(1));
      user("member", now.minusMonths(10));
      user("never", null);
   }

   @Test
   public void takesTheLastLoginOfReaders() {
      grant("reader", READ);
      grant("recent", READ);
      grant("noRole", NO_READ);
      grant("deletedUser", READ);

      final OrganizationLoginsInfo info = info(List.of());

      assertThat(info.getOrganizationId()).isEqualTo("o1");
      assertThat(info.getOrganizationCode()).isEqualTo("ORG");
      assertThat(info.getUserEmails()).containsExactlyInAnyOrder("reader@acme.com", "recent@acme.com");
      assertThat(info.getUsersCount()).isEqualTo(2);
      assertThat(info.getLastLoginDate()).isEqualTo(lastLogins.get("recent"));
      assertThat(info.getProjectsCodes()).containsExactly("PRJ");
   }

   @Test
   public void countsMembersOfTeamsWithRead() {
      grant("reader", READ);
      organization.getPermissions().updateGroupPermissions(Permission.buildWithRoles("g1", READ));
      organization.getPermissions().updateGroupPermissions(Permission.buildWithRoles("g2", NO_READ));
      final Group readers = new Group("Readers", List.of("member", "never"));
      readers.setId("g1");
      final Group others = new Group("Others", List.of("recent"));
      others.setId("g2");

      final OrganizationLoginsInfo info = info(List.of(readers, others));

      assertThat(info.getUserEmails()).containsExactlyInAnyOrder("reader@acme.com", "member@acme.com", "never@acme.com");
      assertThat(info.getLastLoginDate()).isEqualTo(lastLogins.get("member"));
   }

   @Test
   public void readsTeamsOnlyWhenTheyHaveRights() {
      grant("reader", READ);
      final AtomicInteger asked = new AtomicInteger();

      InactiveOrganizations.loginsInfo(organization, users, lastLogins, () -> {
         asked.incrementAndGet();
         return List.of();
      }, Set.of());
      assertThat(asked.get()).isZero();

      organization.getPermissions().updateGroupPermissions(Permission.buildWithRoles("g1", READ));
      InactiveOrganizations.loginsInfo(organization, users, lastLogins, () -> {
         asked.incrementAndGet();
         return List.of();
      }, Set.of());
      assertThat(asked.get()).isEqualTo(1);
   }

   @Test
   public void organizationWithoutAnyLoginIsInactive() {
      grant("never", READ);
      final OrganizationLoginsInfo info = info(List.of());

      assertThat(info.getLastLoginDate()).isNull();
      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(), List.of())).isTrue();

      organization.setPermissions(new Permissions());
      assertThat(info(List.of()).getUserEmails()).isEmpty();
      assertThat(InactiveOrganizations.isInactive(info(List.of()), 12, List.of(), List.of())).isTrue();
   }

   @Test
   public void comparesTheLastLoginWithTheGivenMonths() {
      grant("member", READ);
      final OrganizationLoginsInfo info = info(List.of());

      assertThat(InactiveOrganizations.isInactive(info, 9, List.of(), List.of())).isTrue();
      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(), List.of())).isFalse();
   }

   @Test
   public void neverGoesBelowTheShortestPeriod() {
      grant("recent", READ);
      user("halfYear", now.minusMonths(6));
      grant("halfYear", READ);
      lastLogins.remove("recent");
      users.remove("recent");

      assertThat(InactiveOrganizations.isInactive(info(List.of()), 1, List.of(), List.of())).isFalse();
      assertThat(InactiveOrganizations.isInactive(info(List.of()), 0, List.of(), List.of())).isFalse();
   }

   @Test
   public void whitelistedUsersKeepTheOrganization() {
      grant("reader", READ);
      final OrganizationLoginsInfo info = info(List.of());

      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(), List.of())).isTrue();
      assertThat(InactiveOrganizations.isInactive(info, 12, List.of("acme.com"), List.of())).isFalse();
      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(), List.of("reader@acme.com"))).isFalse();
      assertThat(InactiveOrganizations.isInactive(info, 12, List.of("other.com"), List.of("other@acme.com"))).isTrue();
   }

   private OrganizationLoginsInfo info(final List<Group> groups) {
      return InactiveOrganizations.loginsInfo(organization, users, lastLogins, () -> groups, Set.of("PRJ"));
   }

   private void user(final String id, final ZonedDateTime lastLogin) {
      final User user = new User(id + "@acme.com");
      user.setId(id);
      users.put(id, user);
      if (lastLogin != null) {
         lastLogins.put(id, lastLogin);
      }
   }

   private void grant(final String userId, final Set<Role> roles) {
      organization.getPermissions().updateUserPermissions(Permission.buildWithRoles(userId, roles));
   }
}
