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

import io.lumeer.api.model.AdminOrganization;
import io.lumeer.api.model.AdminOrganizationDetail;
import io.lumeer.api.model.AdminOrganizationsPage;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Payment;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Project;
import io.lumeer.api.model.ResourceType;
import io.lumeer.api.model.Role;
import io.lumeer.api.model.RoleType;
import io.lumeer.api.model.ServiceLimits;
import io.lumeer.api.model.User;
import io.lumeer.api.util.UserUtil;
import io.lumeer.core.adapter.PaymentAdapter;
import io.lumeer.core.cache.WorkspaceCache;
import io.lumeer.core.exception.BadFormatException;
import io.lumeer.engine.api.event.CreateOrUpdateUser;
import io.lumeer.engine.api.event.RemoveUser;
import io.lumeer.engine.api.event.UpdateServiceLimits;
import io.lumeer.storage.api.dao.GroupDao;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.PaymentDao;
import io.lumeer.storage.api.dao.ProjectDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.dao.UserLoginDao;
import io.lumeer.storage.api.exception.ResourceNotFoundException;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;

/**
 * Operations of the administration interface. They work across all organizations regardless of the roles
 * of the current user, hence every public method must start with {@link io.lumeer.core.auth.PermissionsChecker#checkSystemPermission()}.
 */
@RequestScoped
public class AdminFacade extends AbstractFacade {

   public static final int DEFAULT_PAGE_SIZE = 50;
   public static final int MAX_PAGE_SIZE = 200;
   public static final int MAX_FOUND_USERS = 20;
   public static final int MIN_SEARCH_LENGTH = 2;

   private static final String ADMIN_PAYMENT_PREFIX = "admin-";
   /* limits where a value below one means that there is no limit at all */
   private static final Set<Payment.PaymentParam> UNLIMITED_PARAMS = Set.of(Payment.PaymentParam.PROJECTS, Payment.PaymentParam.FILES,
         Payment.PaymentParam.DOCUMENTS, Payment.PaymentParam.RULES_PER_COLLECTION, Payment.PaymentParam.FUNCTIONS_PER_COLLECTION);
   private static final Pattern ID_PATTERN = Pattern.compile("^[0-9a-fA-F]{24}$");

   private static final Logger log = Logger.getLogger(AdminFacade.class.getName());

   @Inject
   private OrganizationDao organizationDao;

   @Inject
   private ProjectDao projectDao;

   @Inject
   private UserDao userDao;

   @Inject
   private UserLoginDao userLoginDao;

   @Inject
   private PaymentDao paymentDao;

   @Inject
   private GroupDao groupDao;

   @Inject
   private WorkspaceCache workspaceCache;

   @Inject
   private Event<UpdateServiceLimits> updateServiceLimitsEvent;

   @Inject
   private Event<CreateOrUpdateUser> createOrUpdateUserEvent;

   @Inject
   private Event<RemoveUser> removeUserEvent;

   /**
    * Lists organizations sorted by the most recent login of any of their users.
    *
    * @param search   optional text searched in organization code, name and in emails of organization users
    * @param page     zero based page index
    * @param pageSize number of organizations per page
    */
   public AdminOrganizationsPage getOrganizations(final String search, final int page, final int pageSize) {
      permissionsChecker.checkSystemPermission();

      final String query = search != null ? search.trim().toLowerCase(Locale.ROOT) : "";
      final int size = pageSize <= 0 ? DEFAULT_PAGE_SIZE : Math.min(pageSize, MAX_PAGE_SIZE);

      final Map<String, ZonedDateTime> usersLastLogins = userLoginDao.getUsersLastLogins();
      final Map<String, Integer> usersCounts = new HashMap<>();
      final Map<String, ZonedDateTime> lastLogins = new HashMap<>();
      final Set<String> organizationsByUser = new HashSet<>();

      userDao.getAllUsers().forEach(user -> {
         if (user.getOrganizations() == null) {
            return;
         }
         final ZonedDateTime lastLogin = usersLastLogins.get(user.getId());
         final boolean matches = !query.isEmpty() && user.getEmail() != null && user.getEmail().toLowerCase(Locale.ROOT).contains(query);
         user.getOrganizations().forEach(organizationId -> {
            usersCounts.merge(organizationId, 1, Integer::sum);
            if (lastLogin != null) {
               lastLogins.merge(organizationId, lastLogin, (a, b) -> a.isAfter(b) ? a : b);
            }
            if (matches) {
               organizationsByUser.add(organizationId);
            }
         });
      });

      final Comparator<Organization> byLastLogin = Comparator.comparing(organization -> lastLogins.get(organization.getId()), Comparator.nullsFirst(Comparator.naturalOrder()));
      final Comparator<Organization> byCreation = Comparator.comparing(Organization::getCreationDate, Comparator.nullsFirst(Comparator.naturalOrder()));

      final List<Organization> organizations = organizationDao.getAllOrganizations().stream()
                                                              .filter(organization -> query.isEmpty() || contains(organization.getCode(), query) || contains(organization.getName(), query) || organizationsByUser.contains(organization.getId()))
                                                              .sorted(byLastLogin.thenComparing(byCreation).reversed())
                                                              .collect(Collectors.toList());

      final List<AdminOrganization> result = organizations.stream()
                                                          .skip((long) Math.max(page, 0) * size)
                                                          .limit(size)
                                                          .map(organization -> createInfo(organization, usersCounts.getOrDefault(organization.getId(), 0), lastLogins.get(organization.getId())))
                                                          .collect(Collectors.toList());

      return new AdminOrganizationsPage(result, organizations.size());
   }

   public AdminOrganizationDetail getOrganization(final String organizationId) {
      permissionsChecker.checkSystemPermission();

      final Organization organization = getOrganizationById(organizationId);
      final Map<String, ZonedDateTime> usersLastLogins = userLoginDao.getUsersLastLogins();
      final List<User> users = userDao.getAllUsers(organizationId);
      final ZonedDateTime lastLogin = users.stream().map(user -> usersLastLogins.get(user.getId()))
                                           .filter(java.util.Objects::nonNull)
                                           .max(Comparator.naturalOrder()).orElse(null);

      return new AdminOrganizationDetail(organization, createInfo(organization, users.size(), lastLogin), computeServiceLimits(organization));
   }

   public List<Payment> getPayments(final String organizationId) {
      permissionsChecker.checkSystemPermission();

      return paymentDao.getPayments(getOrganizationById(organizationId).getId());
   }

   /**
    * Creates a license directly, without the payment gateway.
    */
   public Payment createPayment(final String organizationId, final Payment payment) {
      permissionsChecker.checkSystemPermission();

      final Organization organization = getOrganizationById(organizationId);
      checkPayment(payment);

      final Payment newPayment = new Payment(null, new Date(), Math.max(payment.getAmount(), 0),
            ADMIN_PAYMENT_PREFIX + UUID.randomUUID(), payment.getStart(), payment.getValidUntil(),
            payment.getState() != null ? payment.getState() : Payment.PaymentState.PAID,
            payment.getServiceLevel() != null ? payment.getServiceLevel() : Payment.ServiceLevel.BASIC,
            payment.getUsers(), payment.getLanguage() != null ? payment.getLanguage() : "en",
            payment.getCurrency() != null ? payment.getCurrency() : "EUR", "", null);
      newPayment.setParams(cleanParams(payment.getParams()));
      checkPaymentCollisions(organizationId, newPayment);

      final Payment storedPayment = paymentDao.createPayment(organizationId, newPayment);
      serviceLimitsChanged(organization);

      log.info(() -> String.format("ADMIN %s created license %s in organization %s (%s): %s, params %s",
            authenticatedUser.getUserEmail(), storedPayment.getId(), organization.getCode(), organizationId, storedPayment, storedPayment.getParams()));

      return storedPayment;
   }

   public Payment updatePayment(final String organizationId, final String id, final Payment payment) {
      permissionsChecker.checkSystemPermission();

      final Organization organization = getOrganizationById(organizationId);
      final Payment storedPayment = getPaymentById(organizationId, id);
      checkPayment(payment);

      storedPayment.setStart(payment.getStart());
      storedPayment.setValidUntil(payment.getValidUntil());
      storedPayment.setUsers(payment.getUsers());
      storedPayment.setAmount(Math.max(payment.getAmount(), 0));
      if (payment.getState() != null) {
         storedPayment.setState(payment.getState());
      }
      if (payment.getServiceLevel() != null) {
         storedPayment.setServiceLevel(payment.getServiceLevel());
      }
      if (payment.getCurrency() != null) {
         storedPayment.setCurrency(payment.getCurrency());
      }
      if (payment.getLanguage() != null) {
         storedPayment.setLanguage(payment.getLanguage());
      }
      storedPayment.setParams(cleanParams(payment.getParams()));
      checkPaymentCollisions(organizationId, storedPayment);

      final Payment updatedPayment = paymentDao.updatePayment(organizationId, id, storedPayment);
      serviceLimitsChanged(organization);

      log.info(() -> String.format("ADMIN %s updated license %s in organization %s (%s): %s, params %s",
            authenticatedUser.getUserEmail(), id, organization.getCode(), organizationId, updatedPayment, updatedPayment.getParams()));

      return updatedPayment;
   }

   public void deletePayment(final String organizationId, final String id) {
      permissionsChecker.checkSystemPermission();

      final Organization organization = getOrganizationById(organizationId);
      final Payment storedPayment = getPaymentById(organizationId, id);

      paymentDao.deletePayment(organizationId, id);
      serviceLimitsChanged(organization);

      log.info(() -> String.format("ADMIN %s deleted license %s in organization %s (%s): %s",
            authenticatedUser.getUserEmail(), id, organization.getCode(), organizationId, storedPayment));
   }

   public ServiceLimits getServiceLimits(final String organizationId) {
      permissionsChecker.checkSystemPermission();

      return computeServiceLimits(getOrganizationById(organizationId));
   }

   public List<User> getUsers(final String organizationId) {
      permissionsChecker.checkSystemPermission();

      getOrganizationById(organizationId);
      final Map<String, ZonedDateTime> usersLastLogins = userLoginDao.getUsersLastLogins();

      return userDao.getAllUsers(organizationId).stream()
                    .peek(user -> {
                       user.setOrganizations(Collections.singleton(organizationId));
                       user.setLastLoggedIn(usersLastLogins.get(user.getId()));
                    })
                    .collect(Collectors.toList());
   }

   /**
    * Finds existing users by a part of their email or name.
    */
   public List<User> searchUsers(final String search) {
      permissionsChecker.checkSystemPermission();

      final String query = search != null ? search.trim().toLowerCase(Locale.ROOT) : "";
      if (query.length() < MIN_SEARCH_LENGTH) {
         return Collections.emptyList();
      }

      return userDao.getAllUsers().stream()
                    .filter(user -> contains(user.getEmail(), query) || contains(user.getName(), query))
                    .sorted(Comparator.comparing(User::getEmail, Comparator.nullsLast(Comparator.naturalOrder())))
                    .limit(MAX_FOUND_USERS)
                    .collect(Collectors.toList());
   }

   /**
    * Makes an existing user a member of the organization with the right to read it.
    */
   public User addUser(final String organizationId, final String userId) {
      permissionsChecker.checkSystemPermission();

      final Organization organization = getOrganizationById(organizationId);
      final User user = getUserById(userId);

      user.setOrganizations(UserUtil.mergeOrganizations(user.getOrganizations(), Set.of(organizationId)));
      final User updatedUser = userDao.updateUser(userId, user);
      userCache.updateUser(updatedUser.getEmail(), updatedUser);

      final Organization originalOrganization = organization.copy();
      final Set<Role> roles = new HashSet<>(Set.of(new Role(RoleType.Read)));
      organization.getPermissions().getUserPermissions().stream()
                  .filter(permission -> permission.getId().equals(userId))
                  .forEach(permission -> roles.addAll(permission.getRoles()));
      organization.getPermissions().updateUserPermissions(Permission.buildWithRoles(userId, roles));
      updateOrganization(organization, originalOrganization);

      if (createOrUpdateUserEvent != null) {
         createOrUpdateUserEvent.fire(new CreateOrUpdateUser(organizationId, updatedUser));
      }

      log.info(() -> String.format("ADMIN %s added user %s (%s) to organization %s (%s)",
            authenticatedUser.getUserEmail(), updatedUser.getEmail(), userId, organization.getCode(), organizationId));

      // the stored user is shared through the cache, do not narrow its organizations
      return new User(updatedUser.getId(), updatedUser.getName(), updatedUser.getEmail(), Collections.singleton(organizationId));
   }

   /**
    * Removes the user from the organization, its projects and teams. The user account is kept.
    */
   public void removeUser(final String organizationId, final String userId) {
      permissionsChecker.checkSystemPermission();

      final Organization organization = getOrganizationById(organizationId);
      final User user = getOrganizationUser(organizationId, userId);

      workspaceKeeper.setOrganization(organization);
      projectDao.setOrganization(organization);
      groupDao.setOrganization(organization);

      projectDao.getAllProjects().forEach(project -> {
         final Project originalProject = project.copy();
         project.getPermissions().removeUserPermission(userId);
         final Project updatedProject = projectDao.updateProject(project.getId(), project, originalProject);
         workspaceCache.updateProject(project.getId(), updatedProject);
      });

      final Organization originalOrganization = organization.copy();
      organization.getPermissions().removeUserPermission(userId);
      updateOrganization(organization, originalOrganization);

      groupDao.deleteUserFromGroups(userId);

      final Set<String> organizations = new HashSet<>(user.getOrganizations());
      organizations.remove(organizationId);
      user.setOrganizations(organizations);
      final User updatedUser = userDao.updateUser(userId, user);
      userCache.updateUser(updatedUser.getEmail(), updatedUser);

      if (removeUserEvent != null) {
         removeUserEvent.fire(new RemoveUser(organizationId, updatedUser));
      }

      log.info(() -> String.format("ADMIN %s removed user %s (%s) from organization %s (%s)",
            authenticatedUser.getUserEmail(), updatedUser.getEmail(), userId, organization.getCode(), organizationId));
   }

   /**
    * Sets the rights of an organization user directly on the organization.
    */
   public Organization setUserRoles(final String organizationId, final String userId, final Set<Role> roles) {
      permissionsChecker.checkSystemPermission();

      final Organization organization = getOrganizationById(organizationId);
      final User user = getOrganizationUser(organizationId, userId);

      final Organization originalOrganization = organization.copy();
      organization.getPermissions().updateUserPermissions(Permission.buildWithRoles(userId, roles != null ? roles : Collections.emptySet()));
      final Organization updatedOrganization = updateOrganization(organization, originalOrganization);

      log.info(() -> String.format("ADMIN %s set roles of user %s (%s) in organization %s (%s) to %s",
            authenticatedUser.getUserEmail(), user.getEmail(), userId, organization.getCode(), organizationId, roles));

      return updatedOrganization;
   }

   private Organization updateOrganization(final Organization organization, final Organization originalOrganization) {
      mapResourceUpdateValues(organization);
      final Organization updatedOrganization = organizationDao.updateOrganization(organization.getId(), organization, originalOrganization);
      workspaceCache.updateOrganization(organization.getId(), updatedOrganization);
      return updatedOrganization;
   }

   private AdminOrganization createInfo(final Organization organization, final int usersCount, final ZonedDateTime lastLogin) {
      final AdminOrganization info = new AdminOrganization(organization, usersCount, lastLogin != null ? Date.from(lastLogin.toInstant()) : null);

      projectDao.setOrganization(organization);
      info.setProjectsCount(projectDao.getProjectsCodes().size());

      final Payment latestPayment = paymentDao.getLatestPayment(organization.getId());
      if (latestPayment != null) {
         info.setValidUntil(latestPayment.getValidUntil());
         final Date now = new Date();
         if (latestPayment.getValidUntil() != null && latestPayment.getValidUntil().after(now)) {
            info.setServiceLevel(computeServiceLimits(organization).getServiceLevel());
         }
      }

      return info;
   }

   private ServiceLimits computeServiceLimits(final Organization organization) {
      return new PaymentAdapter(paymentDao, null).computeServiceLimits(organization, false);
   }

   private void serviceLimitsChanged(final Organization organization) {
      workspaceKeeper.clearServiceLimits(organization);

      if (updateServiceLimitsEvent != null) {
         updateServiceLimitsEvent.fire(new UpdateServiceLimits(organization, computeServiceLimits(organization)));
      }
   }

   private void checkPayment(final Payment payment) {
      if (payment == null || payment.getStart() == null || payment.getValidUntil() == null) {
         throw new BadFormatException("License needs both start and end dates.");
      }
      if (!payment.getStart().before(payment.getValidUntil())) {
         throw new BadFormatException("License must start before it ends.");
      }
      if (payment.getUsers() < 1) {
         throw new BadFormatException("License needs at least one user.");
      }
   }

   /* the storage keeps unique start and end dates of payments in an organization */
   private void checkPaymentCollisions(final String organizationId, final Payment payment) {
      final boolean collides = paymentDao.getPayments(organizationId).stream()
                                         .filter(other -> !other.getId().equals(payment.getId()))
                                         .anyMatch(other -> payment.getStart().equals(other.getStart()) || payment.getValidUntil().equals(other.getValidUntil()));
      if (collides) {
         throw new BadFormatException("Another license in the organization has the same start or end date.");
      }
   }

   private Map<Payment.PaymentParam, Object> cleanParams(final Map<Payment.PaymentParam, Object> params) {
      final Map<Payment.PaymentParam, Object> result = new HashMap<>();
      if (params != null) {
         params.forEach((param, value) -> {
            if (param == null || value == null || String.valueOf(value).isBlank()) {
               return;
            }
            if (param == Payment.PaymentParam.GROUPS) {
               result.put(param, Boolean.parseBoolean(String.valueOf(value).trim()));
               return;
            }

            final int number;
            try {
               number = value instanceof Number ? ((Number) value).intValue() : Integer.parseInt(String.valueOf(value).trim());
            } catch (NumberFormatException e) {
               throw new BadFormatException("License parameter " + param + " must be a number.");
            }
            if (number > 0) {
               result.put(param, number);
            } else if (UNLIMITED_PARAMS.contains(param)) {
               result.put(param, -1);
            } else {
               throw new BadFormatException("License parameter " + param + " must be a positive number.");
            }
         });
      }
      return result;
   }

   private Organization getOrganizationById(final String organizationId) {
      checkId(organizationId, ResourceType.ORGANIZATION);
      return organizationDao.getOrganizationById(organizationId);
   }

   private Payment getPaymentById(final String organizationId, final String id) {
      checkId(id, ResourceType.ORGANIZATION);
      final Payment payment = paymentDao.getPaymentByDbId(organizationId, id);
      if (payment == null) {
         throw new ResourceNotFoundException(ResourceType.ORGANIZATION);
      }
      return payment;
   }

   private User getUserById(final String userId) {
      if (userId == null || !ID_PATTERN.matcher(userId).matches()) {
         throw new BadFormatException("Invalid user id.");
      }
      final User user = userDao.getUserById(userId);
      if (user == null) {
         throw new BadFormatException("User does not exist.");
      }
      return user;
   }

   private User getOrganizationUser(final String organizationId, final String userId) {
      final User user = getUserById(userId);
      if (user.getOrganizations() == null || !user.getOrganizations().contains(organizationId)) {
         throw new BadFormatException("User is not a member of the organization.");
      }
      return user;
   }

   private void checkId(final String id, final ResourceType resourceType) {
      if (id == null || !ID_PATTERN.matcher(id).matches()) {
         throw new ResourceNotFoundException(resourceType);
      }
   }

   private boolean contains(final String value, final String query) {
      return value != null && value.toLowerCase(Locale.ROOT).contains(query);
   }

}
