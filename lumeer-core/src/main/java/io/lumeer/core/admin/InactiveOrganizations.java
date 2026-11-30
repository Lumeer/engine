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

import io.lumeer.api.model.Group;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.OrganizationLoginsInfo;
import io.lumeer.api.model.Payment;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.RoleType;
import io.lumeer.api.model.User;
import io.lumeer.api.util.PermissionUtils;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;

import java.time.ZonedDateTime;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Tells which organizations nobody has logged in to for a long time.
 */
public final class InactiveOrganizations {

   /** organizations are never considered inactive sooner */
   public static final int MIN_MONTHS = 9;

   private InactiveOrganizations() {
   }

   /**
    * Collects the users who can read the organization and their most recent login. Only the users named
    * in the permissions of the organization and the members of its teams are checked, nobody else can have a role there.
    *
    * @param groups
    *       gives the teams of the organization, asked only when the organization grants something to teams
    */
   public static OrganizationLoginsInfo loginsInfo(final Organization organization, final Map<String, User> usersById,
         final Map<String, ZonedDateTime> usersLastLogins, final Supplier<List<Group>> groups, final Set<String> projectsCodes) {
      final Permissions permissions = Objects.requireNonNullElse(organization.getPermissions(), new Permissions());
      final Set<Permission> userPermissions = Objects.requireNonNullElse(permissions.getUserPermissions(), Set.of());
      final Set<Permission> groupPermissions = Objects.requireNonNullElse(permissions.getGroupPermissions(), Set.of());

      final Set<String> candidates = userPermissions.stream().map(Permission::getId).filter(Objects::nonNull).collect(Collectors.toSet());
      final List<Group> organizationGroups = groupPermissions.isEmpty() ? List.of() : groups.get();
      organizationGroups.forEach(group -> candidates.addAll(Objects.requireNonNullElse(group.getUsers(), List.<String>of())));

      final List<User> readers = candidates.stream()
                                           .map(usersById::get)
                                           .filter(Objects::nonNull)
                                           .filter(user -> PermissionUtils.getUserRolesInResource(organization, null, organization, user, organizationGroups).contains(RoleType.Read))
                                           .collect(Collectors.toList());

      final Set<String> emails = readers.stream().map(User::getEmail).filter(Objects::nonNull).collect(Collectors.toCollection(HashSet::new));
      final ZonedDateTime lastLogin = readers.stream()
                                             .map(user -> usersLastLogins.get(user.getId()))
                                             .filter(Objects::nonNull)
                                             .max(ZonedDateTime::compareTo)
                                             .orElse(null);

      return new OrganizationLoginsInfo(organization.getId(), organization.getCode(), projectsCodes, emails, lastLogin);
   }

   /**
    * Organizations the system itself needs, the sources of templates and of sample data. They are used without anybody
    * logging in to them, so they are never inactive.
    *
    * @return ids of the organizations from the configuration, without those that are not configured
    */
   public static Set<String> systemOrganizations(final DefaultConfigurationProducer configuration) {
      return Stream.of(DefaultConfigurationProducer.TEMPLATE_ORG_EN, DefaultConfigurationProducer.TEMPLATE_ORG_CS,
                         DefaultConfigurationProducer.SAMPLE_DATA_ORG_EN, DefaultConfigurationProducer.SAMPLE_DATA_ORG_CS)
                   .map(configuration::get)
                   .filter(Objects::nonNull)
                   .map(String::trim)
                   .filter(id -> !id.isEmpty())
                   .collect(Collectors.toSet());
   }

   /**
    * Tells whether the organization has a paid license that has not ended yet, a running one or one that starts later.
    * Such an organization is never inactive, whoever logs in to it.
    */
   public static boolean hasValidLicense(final List<Payment> payments, final Date now) {
      return payments != null && payments.stream().anyMatch(payment ->
            payment.getState() == Payment.PaymentState.PAID
                  && payment.getServiceLevel() != null && payment.getServiceLevel() != Payment.ServiceLevel.FREE
                  && payment.getValidUntil() != null && !payment.getValidUntil().before(now));
   }

   public static boolean isInactive(final OrganizationLoginsInfo info, final int months, final List<String> whitelistedDomains, final List<String> whitelistedEmails) {
      return isLastLoginOlderThanMonths(info, Math.max(months, MIN_MONTHS)) && !containsWhitelistedUsers(info, whitelistedDomains, whitelistedEmails);
   }

   public static boolean isLastLoginOlderThanMonths(final OrganizationLoginsInfo info, final int months) {
      if (info.getLastLoginDate() == null) {
         return true;
      }
      return info.getLastLoginDate().plusMonths(months).isBefore(ZonedDateTime.now());
   }

   public static boolean containsWhitelistedUsers(final OrganizationLoginsInfo info, final List<String> whitelistedDomains, final List<String> whitelistedEmails) {
      return info.getUserEmails().stream().anyMatch(email -> {
         if (whitelistedEmails.contains(email)) {
            return true;
         }
         var emailDomain = email.substring(email.indexOf("@") + 1);
         return !emailDomain.isEmpty() && whitelistedDomains.contains(emailDomain);
      });
   }
}
