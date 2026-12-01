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

import io.lumeer.api.SelectedWorkspace;
import io.lumeer.api.model.InitialUserData;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.OrganizationLoginsInfo;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.Project;
import io.lumeer.api.model.ProjectDescription;
import io.lumeer.api.model.RoleType;
import io.lumeer.api.model.ServiceLimits;
import io.lumeer.api.model.User;
import io.lumeer.api.model.common.Resource;
import io.lumeer.core.admin.InactiveOrganizations;
import io.lumeer.core.cache.WorkspaceCache;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.core.util.CodeGenerator;
import io.lumeer.core.util.Utils;
import io.lumeer.engine.annotation.SystemDataStorage;
import io.lumeer.engine.api.data.DataStorage;
import io.lumeer.storage.api.DataStorageFactory;
import io.lumeer.storage.api.dao.DelayedActionDao;
import io.lumeer.storage.api.dao.FavoriteItemDao;
import io.lumeer.storage.api.dao.GroupDao;
import io.lumeer.storage.api.dao.InformationStoreDao;
import io.lumeer.storage.api.dao.InitialUserDataDao;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.PaymentDao;
import io.lumeer.storage.api.dao.ProjectDao;
import io.lumeer.storage.api.dao.ResourceVariableDao;
import io.lumeer.storage.api.dao.SelectionListDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.dao.UserLoginDao;

import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;

@RequestScoped
public class OrganizationFacade extends AbstractFacade {

   private static final SelectedWorkspace NO_WORKSPACE = new SelectedWorkspace() {
      @Override
      public Optional<Organization> getOrganization() {
         return Optional.empty();
      }

      @Override
      public Optional<Project> getProject() {
         return Optional.empty();
      }
   };

   private static final Logger log = Logger.getLogger(OrganizationFacade.class.getName());

   @Inject
   private OrganizationDao organizationDao;

   @Inject
   private ProjectDao projectDao;

   @Inject
   private ProjectFacade projectFacade;

   @Inject
   private GroupDao groupDao;

   @Inject
   private UserDao userDao;

   @Inject
   private FavoriteItemDao favoriteItemDao;

   @Inject
   private PaymentDao paymentDao;

   @Inject
   private PaymentFacade paymentFacade;

   @Inject
   private WorkspaceCache workspaceCache;

   @Inject
   private DelayedActionDao delayedActionDao;

   @Inject
   private SelectionListDao selectionListDao;

   @Inject
   private ResourceVariableDao resourceVariableDao;

   @Inject
   private InitialUserDataDao initialUserDataDao;

   @Inject
   private InformationStoreDao informationStoreDao;

   @Inject
   private UserLoginDao userLoginDao;

   @Inject
   private DefaultConfigurationProducer configurationProducer;

   @Inject
   private SystemDatabaseConfigurationFacade systemDatabaseConfigurationFacade;

   @Inject
   private DataStorageFactory dataStorageFactory;

   @Inject
   @SystemDataStorage
   private DataStorage systemDataStorage;

   public Organization createOrganization(final Organization organization) {
      Utils.checkCodeSafe(organization.getCode());

      List<Organization> organizations = getOrganizations();
      if (organizations.size() > 0) {
         checkCreateOrganization(organizations);
      }

      Permission defaultUserPermission = Permission.buildWithRoles(getCurrentUserId(), Organization.ROLES);
      organization.getPermissions().updateUserPermissions(defaultUserPermission);
      mapResourceCreationValues(organization);
      organization.setCode(checkOrGenerateCode(organization.getCode(), Collections.emptySet()));

      Organization storedOrganization = organizationDao.createOrganization(organization);

      createOrganizationInUser(storedOrganization.getId());
      createOrganizationScopedRepositories(storedOrganization);

      return storedOrganization;
   }

   private String checkOrGenerateCode(String code, java.util.Collection<String> excludeCodes) {
      Set<String> existingCodes = organizationDao.getOrganizationsCodes();
      existingCodes.removeAll(excludeCodes);
      return CodeGenerator.checkCode(existingCodes, Objects.requireNonNullElse(code, "EMPTY").toUpperCase(), 2, 6);
   }

   public boolean checkCode(String code) {
      Utils.checkCodeSafe(code.toUpperCase());
      return !organizationDao.getOrganizationsCodes().contains(code.toUpperCase());
   }

   private void checkCreateOrganization(List<Organization> organizations) {
      var hasManagedOrganization = organizations.stream().anyMatch(organization -> permissionsChecker.hasRole(organization, RoleType.Manage));
      if (hasManagedOrganization) {
         permissionsChecker.checkSystemPermission();
      }
   }

   public Organization updateOrganization(final String organizationId, final Organization organization) {
      Utils.checkCodeSafe(organization.getCode());
      Organization storedOrganization = checkRoleAndGetOrganization(organizationId, RoleType.Read);

      Organization updatingOrganization = storedOrganization.copy();
      updatingOrganization.patch(organization, permissionsChecker.getActualRoles(storedOrganization));
      mapResourceUpdateValues(updatingOrganization);
      updatingOrganization.setCode(checkOrGenerateCode(updatingOrganization.getCode(), Collections.singleton(storedOrganization.getCode())));

      Organization updatedOrganization = organizationDao.updateOrganization(organizationId, updatingOrganization, storedOrganization);
      workspaceCache.updateOrganization(organizationId, updatedOrganization);

      return mapResource(updatedOrganization);
   }

   public void deleteOrganization(final String organizationId) {
      Organization organization = organizationDao.getOrganizationById(organizationId);
      if (!permissionsChecker.hasSystemPermission()) {
         permissionsChecker.checkCanDelete(organization);
      }

      deleteOrganizationScopedRepositories(organization);

      organizationDao.deleteOrganization(organization.getId());
      workspaceCache.removeOrganization(organizationId);
      removeOrganizationFromUsers(organization.getId());
   }

   public Organization getOrganizationByCode(final String code) {
      final Organization organization = organizationDao.getOrganizationByCode(code);
      permissionsChecker.checkRole(organization, RoleType.Read);

      return mapResource(organization);
   }

   public Organization getOrganizationById(final String id) {
      return mapResource(checkRoleAndGetOrganization(id, RoleType.Read));
   }

   public List<Organization> getOrganizations() {
      User currentUser = authenticatedUser.getCurrentUser();
      Set<String> userOrganizations = currentUser.getOrganizations() != null ? currentUser.getOrganizations() : new HashSet<>();
      if (userOrganizations.isEmpty()) {
         return Collections.emptyList();
      }

      return organizationDao.getOrganizationsByIds(userOrganizations).stream()
                            .filter(organization -> permissionsChecker.hasRole(organization, RoleType.Read))
                            .map(this::mapResource)
                            .collect(Collectors.toList());
   }

   public Map<String, Set<String>> getUsersWithoutReadableOrganizations() {
      permissionsChecker.checkSystemPermission();

      List<Organization> organizations = organizationDao.getAllOrganizations();
      List<User> users = userDao.getAllUsers();
      Map<String, Set<String>> usersWithoutPermissions = new HashMap<>();
      for (User user : users) {
         Set<String> userOrganizations = user.getOrganizations() != null ? user.getOrganizations() : Collections.emptySet();
         List<Organization> organizationsWithoutPermissions = organizations.stream()
                                                                           .filter(organization -> !userOrganizations.contains(organization.getId()) && permissionsChecker.hasRole(organization, RoleType.Read, user.getId()))
                                                                           .collect(Collectors.toList());

         if (organizationsWithoutPermissions.size() > 0) {
            usersWithoutPermissions.put(user.getEmail(), organizationsWithoutPermissions.stream().map(Resource::getCode).collect(Collectors.toSet()));
         }
      }

      return usersWithoutPermissions;
   }

   public void repairUsersWithoutReadableOrganizations() {
      permissionsChecker.checkSystemPermission();

      List<Organization> organizations = organizationDao.getAllOrganizations();
      List<User> users = userDao.getAllUsers();
      for (User user : users) {
         Set<String> userOrganizations = user.getOrganizations() != null ? new HashSet<>(user.getOrganizations()) : new HashSet<>();
         Set<String> organizationsWithoutPermissions = organizations.stream()
                                                                    .filter(organization -> !userOrganizations.contains(organization.getId()) && permissionsChecker.hasRole(organization, RoleType.Read, user.getId()))
                                                                    .map(Organization::getId)
                                                                    .collect(Collectors.toSet());

         if (organizationsWithoutPermissions.size() > 0) {
            userOrganizations.addAll(organizationsWithoutPermissions);
            user.setOrganizations(userOrganizations);
            userDao.updateUser(user.getId(), user);
         }
      }
   }

   private Organization checkRoleAndGetOrganization(final String organizationId, final RoleType role) {
      Organization organization = organizationDao.getOrganizationById(organizationId);
      permissionsChecker.checkRole(organization, role);

      return organization;
   }

   public Permissions getOrganizationPermissions(final String organizationId) {
      return mapResource(checkRoleAndGetOrganization(organizationId, RoleType.UserConfig)).getPermissions();
   }

   public Set<Permission> updateUserPermissions(final String organizationId, final Set<Permission> userPermissions) {
      return updateUserPermissions(organizationId, userPermissions, true);
   }

   public Set<Permission> addUserPermissions(final String organizationId, final Set<Permission> userPermissions) {
      return updateUserPermissions(organizationId, userPermissions, false);
   }

   public Set<Permission> updateUserPermissions(final String organizationId, final Set<Permission> userPermissions, boolean update) {
      Organization organization = checkRoleAndGetOrganization(organizationId, RoleType.UserConfig);

      final Organization originalOrganization = organization.copy();
      if (update) {
         organization.getPermissions().updateUserPermissions(userPermissions);
      } else {
         organization.getPermissions().addUserPermissions(userPermissions);
      }
      mapResourceUpdateValues(organization);

      organizationDao.updateOrganization(organization.getId(), organization, originalOrganization);
      workspaceCache.updateOrganization(organizationId, organization);

      return organization.getPermissions().getUserPermissions();
   }

   public void removeUserPermission(final String organizationId, final String userId) {
      final Organization storedOrganization = checkRoleAndGetOrganization(organizationId, RoleType.UserConfig);
      final Organization organization = storedOrganization.copy();

      projectDao.getAllProjects().forEach(project -> {
         final Project originalProject = project.copy();
         project.getPermissions().removeUserPermission(userId);
         final Project updatedProject = projectDao.updateProject(project.getId(), project, originalProject);
         workspaceCache.updateProject(project.getId(), updatedProject);
      });

      organization.getPermissions().removeUserPermission(userId);
      mapResourceUpdateValues(organization);

      organizationDao.updateOrganization(organization.getId(), organization, storedOrganization);
      workspaceCache.updateOrganization(organizationId, organization);
   }

   public Set<Permission> updateGroupPermissions(final String organizationId, final Set<Permission> groupPermissions) {
      permissionsChecker.checkGroupsHandle();

      final Organization storedOrganization = checkRoleAndGetOrganization(organizationId, RoleType.UserConfig);
      final Organization organization = storedOrganization.copy();

      organization.getPermissions().updateGroupPermissions(groupPermissions);
      mapResourceUpdateValues(organization);

      organizationDao.updateOrganization(organization.getId(), organization, storedOrganization);
      workspaceCache.updateOrganization(organizationId, organization);

      return organization.getPermissions().getGroupPermissions();
   }

   public void removeGroupPermission(final String organizationId, final String groupId) {
      permissionsChecker.checkGroupsHandle();

      final Organization storedOrganization = checkRoleAndGetOrganization(organizationId, RoleType.UserConfig);
      final Organization organization = storedOrganization.copy();

      projectDao.getAllProjects().forEach(project -> {
         final Project originalProject = project.copy();
         project.getPermissions().removeGroupPermission(groupId);
         final Project updatedProject = projectDao.updateProject(project.getId(), project, originalProject);
         workspaceCache.updateProject(project.getId(), updatedProject);
      });

      organization.getPermissions().removeGroupPermission(groupId);
      mapResourceUpdateValues(organization);

      organizationDao.updateOrganization(organization.getId(), organization, storedOrganization);
      workspaceCache.updateOrganization(organizationId, organization);
   }

   public List<Organization> getOrganizationsCapableForProject(final ProjectDescription projectDescription) {
      return getOrganizations().stream().filter(org -> permissionsChecker.hasRole(org, RoleType.ProjectContribute)
      ).filter(org -> {
         final ServiceLimits serviceLimits = paymentFacade.getCurrentServiceLimits(org);
         final long projects = projectDao.getProjectsCount(org);

         if (projects >= serviceLimits.getProjects()) {
            return false;
         }

         if (projectDescription == null) {
            return true;
         }

         return serviceLimits.fitsLimits(projectDescription);
      }).collect(Collectors.toList());
   }

   public InitialUserData getInitialUserData() {
      permissionsChecker.checkSystemPermission();

      return initialUserDataDao.get().stream().filter(datum -> datum.getProjectId() == null).findFirst().orElse(null);
   }

   public InitialUserData setInitialUserData(InitialUserData data) {
      permissionsChecker.checkSystemPermission();

      return initialUserDataDao.upsert(data);
   }

   public int deleteOldOrganizations(int months) {
      permissionsChecker.checkSystemPermission();

      Map<String, Organization> organizationsMap = organizationDao.getAllOrganizations().stream()
                                                                  .collect(Collectors.toMap(Organization::getId, o -> o));

      List<OrganizationLoginsInfo> loginsInfos = getOrganizationsLoginsInfoToDelete(false, months);
      loginsInfos.forEach(info -> {
         Organization organization = organizationsMap.get(info.getOrganizationId());
         if (organization != null) {
            deleteOrganizationScopedRepositories(organization);

            organizationDao.deleteOrganization(organization.getId());
            workspaceCache.removeOrganization(organization.getId());
            removeOrganizationFromUsers(organization.getId());
         }
      });
      return loginsInfos.size();
   }

   public List<OrganizationLoginsInfo> getOrganizationsLoginsInfoToDelete(boolean descending, int months) {
      permissionsChecker.checkSystemPermission();

      List<String> whitelistedDomains = configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_DOMAINS);
      List<String> whitelistedEmails = configurationProducer.getArray(DefaultConfigurationProducer.WHITELIST_USER_EMAILS);
      Set<String> systemOrganizations = InactiveOrganizations.systemOrganizations(configurationProducer);
      return getOrganizationsLoginsInfo(descending)
            .stream()
            .filter(info -> !systemOrganizations.contains(info.getOrganizationId()))
            .filter(info -> InactiveOrganizations.isInactive(info, months, whitelistedDomains, whitelistedEmails))
            // asked last, it reads the payments of the organization
            .filter(info -> !hadPaidLicense(info.getOrganizationId()))
            .collect(Collectors.toList());
   }

   public boolean isLastLoginOlderThanMonths(OrganizationLoginsInfo info, int months) {
      return InactiveOrganizations.isLastLoginOlderThanMonths(info, months);
   }

   public boolean containsWhitelistedUsers(OrganizationLoginsInfo info, List<String> whitelistedDomains, List<String> whitelistedEmails) {
      return InactiveOrganizations.containsWhitelistedUsers(info, whitelistedDomains, whitelistedEmails);
   }

   public List<OrganizationLoginsInfo> getOrganizationsLoginsInfo(boolean descending) {
      permissionsChecker.checkSystemPermission();

      Map<String, User> usersById = userDao.getAllUsers().stream().collect(Collectors.toMap(User::getId, user -> user, (first, second) -> first));
      Map<String, ZonedDateTime> usersLastLogins = userLoginDao.getUsersLastLogins();

      Comparator<OrganizationLoginsInfo> comparator = Comparator.comparing(OrganizationLoginsInfo::getLastLoginDate, Comparator.nullsFirst(Comparator.naturalOrder()));

      return organizationDao.getAllOrganizations().stream().map(organization -> {
                               workspaceKeeper.setOrganization(organization);
                               projectDao.setOrganization(organization);

                               Set<String> projectsCodes = projectDao.getProjectsCodes();

                               return InactiveOrganizations.loginsInfo(organization, usersById, usersLastLogins, () -> groupDao.getAllGroups(organization.getId()), projectsCodes);
                            })
                            .sorted(descending ? comparator.reversed() : comparator)
                            .collect(Collectors.toList());
   }

   private void createOrganizationInUser(final String organizationId) {
      User currentUser = authenticatedUser.getCurrentUser();

      Set<String> groups = currentUser.getOrganizations() != null ? new HashSet<>(currentUser.getOrganizations()) : new HashSet<>();
      groups.add(organizationId);
      currentUser.setOrganizations(groups);

      userDao.updateUser(currentUser.getId(), currentUser);
   }

   // called only after the organization is deleted, a failed delete leaves its members untouched
   // the organization is gone whatever happens here, an id left in the users is removed by the user cleanup
   private void removeOrganizationFromUsers(final String organizationId) {
      try {
         userDao.removeOrganization(organizationId);
      } catch (Exception e) {
         log.log(Level.WARNING, "Unable to remove deleted organization " + organizationId + " from its users.", e);
      }
      userCache.clear();
   }

   /**
    * The payments made in an organization are in its own storage, the licenses set in the administration are in the storage of the request.
    *
    * @return true when the organization ever paid in either of them, and when that cannot be told
    */
   private boolean hadPaidLicense(final String organizationId) {
      if (InactiveOrganizations.hadPaidLicense(paymentDao.getPayments(organizationId))) {
         return true;
      }
      try {
         final DataStorage organizationStorage = dataStorageFactory.getStorage(systemDatabaseConfigurationFacade.getDataStorage(organizationId),
               systemDatabaseConfigurationFacade.getDataStorageDatabase(organizationId), systemDatabaseConfigurationFacade.getDataStorageUseSsl(organizationId));
         return InactiveOrganizations.hadPaidLicense(
               dataStorageFactory.getDaoContextSnapshot(systemDataStorage, organizationStorage, NO_WORKSPACE).getPaymentDao().getPayments(organizationId));
      } catch (Exception e) {
         log.log(Level.WARNING, "Unable to read the payments of organization " + organizationId + " from its storage, it is kept.", e);
         return true;
      }
   }

   private void createOrganizationScopedRepositories(Organization organization) {
      projectDao.setOrganization(organization);
      projectDao.createRepository(organization);
      groupDao.createRepository(organization);
      paymentDao.createRepository(organization);
      favoriteItemDao.createRepository(organization);
      selectionListDao.createRepository(organization);
      resourceVariableDao.createRepository(organization);
      initialUserDataDao.createRepository(organization);
      informationStoreDao.createRepository(organization);
   }

   private void deleteOrganizationScopedRepositories(Organization organization) {
      projectDao.setOrganization(organization);

      workspaceKeeper.setOrganization(organization);
      projectDao.getAllProjects().forEach(project -> projectFacade.deleteProjectScopedRepositories(project));

      projectDao.deleteRepository(organization);
      groupDao.deleteRepository(organization);
      paymentDao.deleteRepository(organization);
      favoriteItemDao.deleteRepository(organization);
      selectionListDao.deleteRepository(organization);
      resourceVariableDao.deleteRepository(organization);
      initialUserDataDao.deleteRepository(organization);
      informationStoreDao.deleteRepository(organization);

      userCache.clear();

      delayedActionDao.deleteAllScheduledActions(organization.getId());
   }
}
