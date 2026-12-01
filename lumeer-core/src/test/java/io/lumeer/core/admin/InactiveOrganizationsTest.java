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
import io.lumeer.api.model.Payment;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.Role;
import io.lumeer.api.model.RoleType;
import io.lumeer.api.model.User;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.ZonedDateTime;
import java.util.Date;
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

   @Test
   public void whitelistIgnoresCaseAndSurroundingSpaces() {
      grant("reader", READ);
      final OrganizationLoginsInfo info = info(List.of());

      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(" Acme.COM "), List.of())).isFalse();
      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(), List.of(" Reader@Acme.com"))).isFalse();

      user("Shouting", now.minusMonths(20));
      users.get("Shouting").setEmail(" SHOUTING@Example.COM ");
      organization.setPermissions(new Permissions());
      grant("Shouting", READ);
      final OrganizationLoginsInfo shouting = info(List.of());

      assertThat(InactiveOrganizations.isInactive(shouting, 12, List.of(), List.of())).isTrue();
      assertThat(InactiveOrganizations.isInactive(shouting, 12, List.of("example.com"), List.of())).isFalse();
      assertThat(InactiveOrganizations.isInactive(shouting, 12, List.of(), List.of("shouting@example.com"))).isFalse();
   }

   @Test
   public void blankWhitelistEntriesProtectNobody() {
      grant("reader", READ);
      user("blank", now.minusMonths(20));
      users.get("blank").setEmail(" ");
      grant("blank", READ);
      user("noDomain", now.minusMonths(20));
      users.get("noDomain").setEmail("nodomain@");
      grant("noDomain", READ);
      final OrganizationLoginsInfo info = info(List.of());

      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(""), List.of(""))).isTrue();
      assertThat(InactiveOrganizations.isInactive(info, 12, List.of(" ", ""), List.of("  "))).isTrue();
      assertThat(InactiveOrganizations.isInactive(info, 12, null, null)).isTrue();
   }

   @Test
   public void normalizesEmails() {
      assertThat(InactiveOrganizations.normalizeEmail(" Some.One@Example.COM ")).isEqualTo("some.one@example.com");
      assertThat(InactiveOrganizations.normalizeEmail(null)).isEmpty();
      assertThat(InactiveOrganizations.normalizeEmails(List.of(" A@example.com", "a@EXAMPLE.com", "", "  "))).containsExactly("a@example.com");
      assertThat(InactiveOrganizations.normalizeEmails(null)).isEmpty();
      assertThat(InactiveOrganizations.emailDomain(" Some.One@Example.COM ")).isEqualTo("example.com");
      assertThat(InactiveOrganizations.emailDomain("nodomain@")).isEmpty();
      assertThat(InactiveOrganizations.emailDomain(null)).isEmpty();
   }

   @Test
   public void organizationsOfTemplatesAndSampleDataBelongToTheSystem() {
      final DefaultConfigurationProducer configuration = Mockito.mock(DefaultConfigurationProducer.class);
      Mockito.when(configuration.get(DefaultConfigurationProducer.TEMPLATE_ORG_EN)).thenReturn("5aedf1030b4e0ec3f46502d1");
      Mockito.when(configuration.get(DefaultConfigurationProducer.TEMPLATE_ORG_CS)).thenReturn(" 5aedf1030b4e0ec3f46502d2 ");
      Mockito.when(configuration.get(DefaultConfigurationProducer.SAMPLE_DATA_ORG_EN)).thenReturn("5aedf1030b4e0ec3f46502d1");
      Mockito.when(configuration.get(DefaultConfigurationProducer.SAMPLE_DATA_ORG_CS)).thenReturn("");

      assertThat(InactiveOrganizations.systemOrganizations(configuration)).containsExactlyInAnyOrder("5aedf1030b4e0ec3f46502d1", "5aedf1030b4e0ec3f46502d2");
   }

   @Test
   public void nothingBelongsToTheSystemWithoutConfiguration() {
      final DefaultConfigurationProducer configuration = Mockito.mock(DefaultConfigurationProducer.class);

      assertThat(InactiveOrganizations.systemOrganizations(configuration)).isEmpty();
   }

   @Test
   public void paidLicenseProtectsWhateverItsValidity() {
      final Date today = new Date();
      final Date past = new Date(today.getTime() - 86_400_000L);
      final Date future = new Date(today.getTime() + 86_400_000L);
      final Date farFuture = new Date(today.getTime() + 30 * 86_400_000L);
      final Date twoYearsAgo = new Date(today.getTime() - 730 * 86_400_000L);
      final Date threeYearsAgo = new Date(today.getTime() - 1095 * 86_400_000L);

      // a license that ended long ago
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(threeYearsAgo, twoYearsAgo, Payment.PaymentState.PAID, Payment.ServiceLevel.BASIC)))).isTrue();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, past, Payment.PaymentState.PAID, Payment.ServiceLevel.CORPORATE)))).isTrue();
      // a running one
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.PAID, Payment.ServiceLevel.BASIC)))).isTrue();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.PAID, Payment.ServiceLevel.CORPORATE)))).isTrue();
      // one that only starts later
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(future, farFuture, Payment.PaymentState.PAID, Payment.ServiceLevel.BASIC)))).isTrue();
      // one without dates
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(null, null, Payment.PaymentState.PAID, Payment.ServiceLevel.BASIC)))).isTrue();
      // one among payments that do not count
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.PAID, Payment.ServiceLevel.FREE),
            license(past, future, Payment.PaymentState.CANCELED, Payment.ServiceLevel.BASIC),
            license(threeYearsAgo, twoYearsAgo, Payment.PaymentState.PAID, Payment.ServiceLevel.BASIC)))).isTrue();
   }

   @Test
   public void paidLicenseCreatedByAdministratorProtects() {
      final Date today = new Date();
      final Date twoYearsAgo = new Date(today.getTime() - 730 * 86_400_000L);
      final Date threeYearsAgo = new Date(today.getTime() - 1095 * 86_400_000L);
      // the administrator creates the license directly as paid, without an amount and without a payment at the provider
      final Payment created = new Payment(null, today, 0, null, threeYearsAgo, twoYearsAgo, Payment.PaymentState.PAID, Payment.ServiceLevel.BASIC, 10, "en", "EUR", null, null);

      assertThat(InactiveOrganizations.hadPaidLicense(List.of(created))).isTrue();
   }

   @Test
   public void freeUnpaidCanceledAndRefundedPaymentsDoNotProtect() {
      final Date today = new Date();
      final Date past = new Date(today.getTime() - 86_400_000L);
      final Date future = new Date(today.getTime() + 86_400_000L);

      assertThat(InactiveOrganizations.hadPaidLicense(List.of())).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(null)).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.PAID, Payment.ServiceLevel.FREE)))).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.PAID, null)))).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.CREATED, Payment.ServiceLevel.BASIC)))).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.CANCELED, Payment.ServiceLevel.BASIC)))).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.REFUNDED, Payment.ServiceLevel.BASIC)))).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.TIMEOUTED, Payment.ServiceLevel.BASIC)))).isFalse();
      assertThat(InactiveOrganizations.hadPaidLicense(List.of(license(past, future, Payment.PaymentState.AUTHORIZED, Payment.ServiceLevel.BASIC)))).isFalse();
   }

   private Payment license(final Date start, final Date validUntil, final Payment.PaymentState state, final Payment.ServiceLevel serviceLevel) {
      return new Payment(null, null, 0, null, start, validUntil, state, serviceLevel, 10, "en", "EUR", null, null);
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
