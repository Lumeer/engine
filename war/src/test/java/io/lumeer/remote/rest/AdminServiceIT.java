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
package io.lumeer.remote.rest;

import static org.assertj.core.api.Assertions.assertThat;

import io.lumeer.api.model.AdminJob;
import io.lumeer.api.model.Group;
import io.lumeer.api.model.NotificationType;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Payment;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.Role;
import io.lumeer.api.model.RoleType;
import io.lumeer.api.model.ServiceLimits;
import io.lumeer.api.model.User;
import io.lumeer.api.model.UserCleanupIdentity;
import io.lumeer.api.model.UserNotification;
import io.lumeer.core.admin.AdminJobStore;
import io.lumeer.core.auth.AuthenticatedUser;
import io.lumeer.core.facade.OrganizationFacade;
import io.lumeer.engine.api.data.DataDocument;
import io.lumeer.storage.api.dao.GroupDao;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.UserCleanupIdentityDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.dao.UserLoginDao;
import io.lumeer.storage.api.dao.UserNotificationDao;

import com.fasterxml.jackson.databind.JsonNode;
import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import jakarta.inject.Inject;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@ExtendWith(ArquillianExtension.class)
public class AdminServiceIT extends ServiceIntegrationTestBase {

   private static final String USER = AuthenticatedUser.DEFAULT_EMAIL;
   private static final String TEST_USER_HEADER = "Test-User";

   private static final String CODE1 = "ADM1";
   private static final String CODE2 = "ADM2";
   private static final String NAME1 = "First administered";
   private static final String NAME2 = "Second administered";
   private static final String COLOR = "#ff0000";
   private static final String ICON = "fa-search";

   private static final long DAY = TimeUnit.DAYS.toMillis(1);

   private static final String DELETED_ORGANIZATION_ID = "5aedf1030b4e0ec3f46502d8";
   private static final String USERS_CLEANUP_PATH = "cleanup/users";
   private static final List<String> USERS_CLEANUP_COUNTERS = List.of("usersUpdated", "userCandidates", "usersDeleted", "usersSkipped", "usersReturned",
         "identitiesRemoved", "identitiesFailed", "identitiesSkipped", "usersWithoutIdentity", "failed");

   private String adminUrl;
   private String organizationsUrl;
   private Organization organization1;
   private Organization organization2;

   @Inject
   private OrganizationFacade organizationFacade;

   @Inject
   private OrganizationDao organizationDao;

   @Inject
   private UserDao userDao;

   @Inject
   private GroupDao groupDao;

   @Inject
   private UserLoginDao userLoginDao;

   @Inject
   private UserNotificationDao userNotificationDao;

   @Inject
   private UserCleanupIdentityDao userCleanupIdentityDao;

   @Inject
   private AdminJobStore adminJobStore;

   @BeforeEach
   public void prepare() {
      userDao.createUser(new User(USER));

      adminUrl = basePath() + "admin";
      organizationsUrl = adminUrl + "/organizations";

      organization1 = organizationFacade.createOrganization(new Organization(CODE1, NAME1, ICON, COLOR, null, null, null));
      organization2 = organizationFacade.createOrganization(new Organization(CODE2, NAME2, ICON, COLOR, null, null, null));
   }

   @Test
   public void testOrganizationsSortedByLastActivity() throws InterruptedException {
      final User user1 = createUser("first", organization1.getId());
      final User user2 = createUser("second", organization2.getId());

      userLoginDao.userLoggedIn(user2.getId());
      Thread.sleep(20);
      userLoginDao.userLoggedIn(user1.getId());

      JsonNode page = get(client.target(organizationsUrl), JsonNode.class);
      assertThat(page.get("totalCount").asInt()).isGreaterThanOrEqualTo(2);
      List<String> codes = codes(page);
      assertThat(codes).contains(CODE1, CODE2);
      assertThat(codes.indexOf(CODE1)).isLessThan(codes.indexOf(CODE2));

      Thread.sleep(20);
      userLoginDao.userLoggedIn(user2.getId());

      page = get(client.target(organizationsUrl), JsonNode.class);
      codes = codes(page);
      assertThat(codes.indexOf(CODE2)).isLessThan(codes.indexOf(CODE1));

      final JsonNode first = page.get("organizations").get(codes.indexOf(CODE2));
      assertThat(first.get("id").asText()).isEqualTo(organization2.getId());
      assertThat(first.get("name").asText()).isEqualTo(NAME2);
      assertThat(first.get("usersCount").asInt()).isEqualTo(2);
      assertThat(first.get("projectsCount").asInt()).isEqualTo(0);
      assertThat(first.get("serviceLevel").asText()).isEqualTo("FREE");
      assertThat(first.get("lastLogin").asLong()).isGreaterThan(0);
      assertThat(first.get("validUntil").isNull()).isTrue();
   }

   @Test
   public void testInactiveOrganizationsAreListed() {
      final Organization abandoned = createAbandonedOrganization();
      userLoginDao.userLoggedIn(userDao.getUserByEmail(USER).getId());

      final JsonNode inactive = get(client.target(basePath() + "userLogins/delete").queryParam("monthsOld", 12), JsonNode.class);

      final List<String> ids = new ArrayList<>();
      inactive.forEach(organization -> ids.add(organization.get("organizationId").asText()));
      assertThat(ids).contains(abandoned.getId()).doesNotContain(organization1.getId(), organization2.getId());
   }

   @Test
   public void testOrganizationWithPaidLicenseIsNeverDeleted() throws InterruptedException {
      final long now = System.currentTimeMillis();
      final Organization abandoned = createAbandonedOrganization();
      final Organization licensed = createAbandonedOrganization("ADM4");
      final Organization expired = createAbandonedOrganization("ADM5");
      final Organization free = createAbandonedOrganization("ADM6");
      createLicense(licensed, license(now - DAY, now + 30 * DAY, Payment.ServiceLevel.BASIC, 10));
      createLicense(expired, license(now - 1095 * DAY, now - 730 * DAY, Payment.ServiceLevel.CORPORATE, 10));
      createLicense(free, license(now - DAY, now + 30 * DAY, Payment.ServiceLevel.FREE, 10));

      final JsonNode inactive = get(client.target(basePath() + "userLogins/delete").queryParam("monthsOld", 12), JsonNode.class);
      final List<String> listed = new ArrayList<>();
      inactive.forEach(organization -> listed.add(organization.get("organizationId").asText()));
      assertThat(listed).contains(abandoned.getId(), free.getId()).doesNotContain(licensed.getId(), expired.getId());

      final WebTarget cleanup = client.target(adminUrl).path("cleanup/organizations");
      assertThat(cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke().getStatusInfo()).isEqualTo(Response.Status.OK);
      final AdminJob job = waitForJob(cleanup);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.getFailed()).isZero();

      final Set<String> ids = organizationDao.getAllOrganizations().stream().map(Organization::getId).collect(Collectors.toSet());
      assertThat(ids).contains(licensed.getId(), expired.getId()).doesNotContain(abandoned.getId(), free.getId());
   }

   @Test
   public void testOrganizationsCleanupRunsInBackground() throws InterruptedException {
      final Organization abandoned = createAbandonedOrganization();
      userLoginDao.userLoggedIn(userDao.getUserByEmail(USER).getId());
      final WebTarget cleanup = client.target(adminUrl).path("cleanup/organizations");

      final Response response = cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      final AdminJob started = response.readEntity(AdminJob.class);
      assertThat(started.getName()).isEqualTo(AdminJob.ORGANIZATIONS_CLEANUP);
      assertThat(started.getStartedAt()).isNotNull();

      final AdminJob job = waitForJob(cleanup);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.isDryRun()).isFalse();
      assertThat(job.getOrganizations()).isGreaterThanOrEqualTo(1);
      assertThat(job.getOrganizationsDeleted()).isEqualTo(job.getOrganizations());
      assertThat(job.getFailed()).isZero();
      assertThat(job.getFinishedAt()).isNotNull();

      final Set<String> ids = organizationDao.getAllOrganizations().stream().map(Organization::getId).collect(Collectors.toSet());
      assertThat(ids).contains(organization1.getId(), organization2.getId()).doesNotContain(abandoned.getId());
   }

   @Test
   public void testOrphansAreCountedAndRemovedInBackground() throws InterruptedException {
      final WebTarget orphans = client.target(adminUrl).path("cleanup/orphans");

      Response response = orphans.request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);

      AdminJob job = waitForJob(orphans);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.isDryRun()).isTrue();
      assertThat(job.getOrphanKinds()).containsOnlyKeys("ORGANIZATION", "PROJECT", "TABLE_DATA", "LINK_DATA", "NOTIFICATIONS", "SCHEDULED_ACTIONS", "FILE_ATTACHMENTS");
      assertThat(job.getOrphansRemoved()).isZero();

      response = orphans.queryParam("remove", true).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);

      job = waitForJob(orphans);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.isDryRun()).isFalse();
      assertThat(job.getOrphansRemoved()).isEqualTo(job.getOrphans());
      assertThat(job.getFailed()).isZero();
   }

   @Test
   public void testCleanupIsOnlyForAdministrators() {
      for (final String path : List.of("cleanup/organizations", "cleanup/orphans")) {
         final WebTarget target = client.target(adminUrl).path(path);
         assertThat(target.request(MediaType.APPLICATION_JSON).header(TEST_USER_HEADER, "nobody@example.com").buildGet().invoke().getStatusInfo())
               .isEqualTo(Response.Status.FORBIDDEN);
         assertThat(target.request(MediaType.APPLICATION_JSON).header(TEST_USER_HEADER, "nobody@example.com").buildPost(Entity.json("")).invoke().getStatusInfo())
               .isEqualTo(Response.Status.FORBIDDEN);
      }
   }

   @Test
   public void testUsersCleanupDeletesUsersWithoutOrganization() throws InterruptedException {
      final long now = System.currentTimeMillis();
      final User admin = userDao.getUserByEmail(USER);
      userLoginDao.userLoggedIn(admin.getId());

      // the only organization of this user is deleted and the last login is older than the protection period
      final User away = createOldUser("away", DELETED_ORGANIZATION_ID);
      away.setAuthIds(Set.of("auth0|away-" + UUID.randomUUID()));
      userDao.updateUser(away.getId(), away);
      final long awayLogin = now - 600 * DAY;
      createLogin(away, awayLogin);
      userNotificationDao.createNotification(new UserNotification(away.getId(), ZonedDateTime.now().minusDays(600), false, null, NotificationType.ORGANIZATION_SHARED, new DataDocument()));
      // this one never logged in and has no identity
      final User never = createOldUser("never");

      final WebTarget cleanup = client.target(adminUrl).path(USERS_CLEANUP_PATH);
      final WebTarget preview = cleanup.path("preview").queryParam("monthsOld", 12);

      final JsonNode firstPreview = get(preview, JsonNode.class);
      assertThat(firstPreview.get("months").asInt()).isEqualTo(12);
      assertThat(firstPreview.get("usersCount").asInt()).isEqualTo(3);
      assertThat(firstPreview.get("membersCount").asInt()).isEqualTo(1);
      assertThat(firstPreview.get("withoutOrganizationCount").asInt()).isEqualTo(2);
      assertThat(firstPreview.get("protectedCount").asInt()).isZero();
      assertThat(firstPreview.get("protectedCounts").get("RECENT_LOGIN").asInt()).isZero();
      assertThat(firstPreview.get("candidatesCount").asInt()).isEqualTo(2);
      assertThat(candidateIds(firstPreview)).containsExactlyInAnyOrder(away.getId(), never.getId());

      final JsonNode awayCandidate = candidate(firstPreview, away.getId());
      assertThat(awayCandidate.get("email").asText()).isEqualTo(away.getEmail());
      assertThat(awayCandidate.get("lastLogin").asLong()).isEqualTo(awayLogin);
      assertThat(awayCandidate.get("createdAt").asLong()).isEqualTo(new ObjectId(away.getId()).getDate().getTime());
      final JsonNode neverCandidate = candidate(firstPreview, never.getId());
      assertThat(neverCandidate.get("lastLogin").isNull()).isTrue();
      assertThat(neverCandidate.get("createdAt").asLong()).isEqualTo(new ObjectId(never.getId()).getDate().getTime());

      // the preview changes nothing
      assertThat(get(preview, JsonNode.class)).isEqualTo(firstPreview);
      assertThat(userDao.getUserById(away.getId()).getOrganizations()).containsExactly(DELETED_ORGANIZATION_ID);
      assertThat(userDao.getUserById(never.getId())).isNotNull();
      assertThat(userLoginDao.getUsersLastLogins()).containsKey(away.getId());
      assertThat(userNotificationDao.getRecentNotifications(away.getId())).hasSize(1);
      assertThat(get(cleanup, AdminJob.class).getState()).isEqualTo(AdminJob.State.NONE);

      final Response response = cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      final AdminJob started = response.readEntity(AdminJob.class);
      assertThat(started.getName()).isEqualTo(AdminJob.USERS_CLEANUP);
      assertThat(started.getStartedAt()).isNotNull();

      final AdminJob job = waitForJob(cleanup);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.getMessage()).isNull();
      assertThat(job.getFinishedAt()).isNotNull();
      assertThat(job.getUsersUpdated()).isEqualTo(1);
      assertThat(job.getUserCandidates()).isEqualTo(2);
      assertThat(job.getUsersDeleted()).isEqualTo(2);
      assertThat(job.getUsersSkipped()).isZero();
      assertThat(job.getUsersReturned()).isZero();
      // there is no Auth0 with the security switched off
      assertThat(job.getIdentitiesSkipped()).isEqualTo(1);
      assertThat(job.getIdentitiesRemoved()).isZero();
      assertThat(job.getIdentitiesFailed()).isZero();
      assertThat(job.getUsersWithoutIdentity()).isEqualTo(1);
      assertThat(job.getFailed()).isZero();

      final JsonNode jobJson = get(cleanup, JsonNode.class);
      USERS_CLEANUP_COUNTERS.forEach(counter -> assertThat(jobJson.has(counter)).as(counter).isTrue());
      assertThat(jobJson.get("usersDeleted").asInt()).isEqualTo(2);
      assertThat(jobJson.get("phase").asText()).isEqualTo("DELETING_USERS");

      assertThat(userDao.getUserById(away.getId())).isNull();
      assertThat(userDao.getUserById(never.getId())).isNull();
      assertThat(userLoginDao.getUsersLastLogins()).doesNotContainKey(away.getId()).containsKey(admin.getId());
      assertThat(userNotificationDao.getRecentNotifications(away.getId())).isEmpty();
      assertThat(userDao.getUserById(admin.getId())).isNotNull();
      assertThat(get(cleanup.path("identities"), JsonNode.class)).isEmpty();

      final JsonNode lastPreview = get(preview, JsonNode.class);
      assertThat(lastPreview.get("usersCount").asInt()).isEqualTo(1);
      assertThat(lastPreview.get("candidates")).isEmpty();
   }

   @Test
   public void testUsersCleanupKeepsMembersAndProtectedUsers() throws InterruptedException {
      final User admin = userDao.getUserByEmail(USER);
      // an administrator who belongs to no organization
      for (final Organization organization : List.of(organization1, organization2)) {
         final Organization stored = organizationDao.getOrganizationById(organization.getId());
         stored.getPermissions().removeUserPermission(admin.getId());
         organizationDao.updateOrganization(stored.getId(), stored);
         workspaceCache.updateOrganization(stored.getId(), stored);
      }
      admin.setOrganizations(Set.of());
      userDao.updateUser(admin.getId(), admin);

      final User member = createOldUser("member", DELETED_ORGANIZATION_ID, organization1.getId());
      final User recent = createOldUser("recent");
      userLoginDao.userLoggedIn(recent.getId());
      final User fresh = createUser("fresh");

      final WebTarget cleanup = client.target(adminUrl).path(USERS_CLEANUP_PATH);

      final JsonNode preview = get(cleanup.path("preview").queryParam("monthsOld", 12), JsonNode.class);
      assertThat(preview.get("usersCount").asInt()).isEqualTo(4);
      assertThat(preview.get("membersCount").asInt()).isEqualTo(1);
      assertThat(preview.get("withoutOrganizationCount").asInt()).isEqualTo(3);
      assertThat(preview.get("protectedCount").asInt()).isEqualTo(3);
      assertThat(preview.get("protectedCounts").get("ADMINISTRATOR").asInt()).isEqualTo(1);
      assertThat(preview.get("protectedCounts").get("RECENT_LOGIN").asInt()).isEqualTo(1);
      assertThat(preview.get("protectedCounts").get("NEW_ACCOUNT").asInt()).isEqualTo(1);
      assertThat(preview.get("protectedCounts").get("WHITELISTED_EMAIL").asInt()).isZero();
      assertThat(preview.get("protectedCounts").get("WHITELISTED_DOMAIN").asInt()).isZero();
      assertThat(preview.get("protectedCounts").get("INCOMPLETE_DATA").asInt()).isZero();
      assertThat(preview.get("candidatesCount").asInt()).isZero();
      assertThat(preview.get("candidates")).isEmpty();

      // a period shorter than the shortest allowed is raised
      assertThat(get(cleanup.path("preview").queryParam("monthsOld", 1), JsonNode.class).get("months").asInt()).isEqualTo(9);
      // a period that is not given is the default one
      assertThat(get(cleanup.path("preview"), JsonNode.class).get("months").asInt()).isEqualTo(12);

      assertThat(cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke().getStatusInfo()).isEqualTo(Response.Status.OK);
      final AdminJob job = waitForJob(cleanup);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.getUsersUpdated()).isEqualTo(1);
      assertThat(job.getUserCandidates()).isZero();
      assertThat(job.getUsersDeleted()).isZero();
      assertThat(job.getFailed()).isZero();

      // only the organization that does not exist is removed
      assertThat(userDao.getUserById(member.getId()).getOrganizations()).containsExactly(organization1.getId());
      assertThat(userDao.getUserById(recent.getId())).isNotNull();
      assertThat(userDao.getUserById(fresh.getId())).isNotNull();
      assertThat(userDao.getUserById(admin.getId())).isNotNull();
   }

   @Test
   public void testUsersCleanupKeepsMembersOfTeams() throws InterruptedException {
      userLoginDao.userLoggedIn(userDao.getUserByEmail(USER).getId());
      // neither has an organization in the list nor is named in the permissions of an organization, only the team tells them apart
      final User teammate = createOldUser("teammate");
      final User loner = createOldUser("loner");
      groupDao.setOrganization(organization1);
      groupDao.createGroup(new Group("Cleanup team", List.of(teammate.getId())));

      final WebTarget cleanup = client.target(adminUrl).path(USERS_CLEANUP_PATH);

      final JsonNode preview = get(cleanup.path("preview").queryParam("monthsOld", 12), JsonNode.class);
      assertThat(preview.get("usersCount").asInt()).isEqualTo(3);
      assertThat(preview.get("membersCount").asInt()).isEqualTo(2);
      assertThat(preview.get("protectedCounts").get("INCOMPLETE_DATA").asInt()).isZero();
      assertThat(candidateIds(preview)).containsExactly(loner.getId());

      assertThat(cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke().getStatusInfo()).isEqualTo(Response.Status.OK);
      final AdminJob job = waitForJob(cleanup);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.getMessage()).isNull();
      assertThat(job.getUserCandidates()).isEqualTo(1);
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getUsersSkipped()).isZero();
      assertThat(job.getFailed()).isZero();

      assertThat(userDao.getUserById(teammate.getId())).isNotNull();
      assertThat(userDao.getUserById(loner.getId())).isNull();
   }

   @Test
   public void testUsersCleanupRefusesImplausibleData() throws InterruptedException {
      // nobody has a login record, although there are users
      final User never = createOldUser("never");
      final WebTarget cleanup = client.target(adminUrl).path(USERS_CLEANUP_PATH);

      Response response = cleanup.path("preview").queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildGet().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      assertThat(response.readEntity(String.class)).contains("no login records");

      // the job checks the same when it starts and deletes nobody
      response = cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      final AdminJob job = waitForJob(cleanup);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FAILED);
      assertThat(job.getMessage()).contains("no login records");
      assertThat(job.getUsersDeleted()).isZero();
      assertThat(userDao.getUserById(never.getId())).isNotNull();
   }

   @Test
   public void testUsersCleanupNeverRunsWithAnotherJob() {
      final User never = createOldUser("never");
      userLoginDao.userLoggedIn(userDao.getUserByEmail(USER).getId());
      final WebTarget cleanup = client.target(adminUrl).path(USERS_CLEANUP_PATH);

      final AdminJob orphans = runningJob(AdminJob.ORPHANS);
      Response response = cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      assertThat(response.readEntity(String.class)).isEqualTo("Another administration job is running.");
      finishJob(orphans);

      final AdminJob usersCleanup = runningJob(AdminJob.USERS_CLEANUP);
      response = cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      assertThat(response.readEntity(String.class)).isEqualTo("Another administration job is running.");
      response = client.target(adminUrl).path("cleanup/organizations").queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      response.close();
      assertThat(get(cleanup, AdminJob.class).getState()).isEqualTo(AdminJob.State.RUNNING);
      finishJob(usersCleanup);

      assertThat(userDao.getUserById(never.getId())).isNotNull();
   }

   @Test
   public void testUsersCleanupLeftovers() {
      final String returningEmail = "returning-" + UUID.randomUUID() + "@example.com";
      final String returningAuthId = "TEST:" + returningEmail;
      final String heldEmailAuthId = "auth0|held-" + UUID.randomUUID();
      final String freeAuthId = "auth0|free-" + UUID.randomUUID();
      final User holder = createUser("holder");
      final ZonedDateTime deletedAt = ZonedDateTime.now(ZoneOffset.UTC).minusDays(3).withNano(0);

      userCleanupIdentityDao.upsert(new UserCleanupIdentity(returningAuthId, "5aedf1030b4e0ec3f46502a1", "old-" + returningEmail, UserCleanupIdentity.State.FAILED,
            "Auth0 refused the request.", deletedAt, deletedAt.plusMinutes(1)));
      userCleanupIdentityDao.upsert(new UserCleanupIdentity(heldEmailAuthId, "5aedf1030b4e0ec3f46502a2", " " + holder.getEmail().toUpperCase() + " ", UserCleanupIdentity.State.PENDING,
            null, deletedAt.plusHours(1), deletedAt.plusHours(1)));
      userCleanupIdentityDao.upsert(new UserCleanupIdentity(freeAuthId, "5aedf1030b4e0ec3f46502a3", "free-" + UUID.randomUUID() + "@example.com", UserCleanupIdentity.State.PENDING,
            null, deletedAt.plusHours(2), deletedAt.plusHours(2)));

      final WebTarget identities = client.target(adminUrl).path(USERS_CLEANUP_PATH).path("identities");

      JsonNode leftovers = get(identities, JsonNode.class);
      assertThat(authIds(leftovers)).containsExactly(returningAuthId, heldEmailAuthId, freeAuthId);

      final JsonNode failed = leftover(leftovers, returningAuthId);
      assertThat(failed.get("userId").asText()).isEqualTo("5aedf1030b4e0ec3f46502a1");
      assertThat(failed.get("email").asText()).isEqualTo("old-" + returningEmail);
      assertThat(failed.get("state").asText()).isEqualTo("FAILED");
      assertThat(failed.get("error").asText()).isEqualTo("Auth0 refused the request.");
      assertThat(failed.get("createdAt").asLong()).isEqualTo(deletedAt.toInstant().toEpochMilli());
      assertThat(failed.get("updatedAt").asLong()).isEqualTo(deletedAt.plusMinutes(1).toInstant().toEpochMilli());
      assertThat(failed.get("inUse").asBoolean()).isFalse();

      // a user has the email again
      final JsonNode heldEmail = leftover(leftovers, heldEmailAuthId);
      assertThat(heldEmail.get("state").asText()).isEqualTo("NOT_ATTEMPTED");
      assertThat(heldEmail.get("error").isNull()).isTrue();
      assertThat(heldEmail.get("inUse").asBoolean()).isTrue();

      assertThat(leftover(leftovers, freeAuthId).get("state").asText()).isEqualTo("NOT_ATTEMPTED");
      assertThat(leftover(leftovers, freeAuthId).get("inUse").asBoolean()).isFalse();

      // the person logs in again with the identity that was not deleted and gets a new account
      final Response login = request(client.target(basePath()).path("users/current"), returningEmail).buildGet().invoke();
      assertThat(login.getStatusInfo()).isEqualTo(Response.Status.OK);
      login.close();
      assertThat(userDao.getUserByEmail(returningEmail)).isNotNull();

      leftovers = get(identities, JsonNode.class);
      assertThat(leftover(leftovers, returningAuthId).get("inUse").asBoolean()).isTrue();
      assertThat(leftover(leftovers, freeAuthId).get("inUse").asBoolean()).isFalse();

      // the entries cannot be removed while the cleanup runs, and those that are not failed may be in progress
      final AdminJob running = runningJob(AdminJob.USERS_CLEANUP);
      leftovers = get(identities, JsonNode.class);
      assertThat(leftover(leftovers, returningAuthId).get("state").asText()).isEqualTo("FAILED");
      assertThat(leftover(leftovers, freeAuthId).get("state").asText()).isEqualTo("PENDING");

      Response response = identities.queryParam("authId", freeAuthId).request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      assertThat(response.readEntity(String.class)).contains("The user cleanup is running");
      response = identities.path("all").request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      assertThat(response.readEntity(String.class)).contains("The user cleanup is running");
      assertThat(userCleanupIdentityDao.getAll()).hasSize(3);
      finishJob(running);

      // remove one
      response = identities.request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      response.close();
      assertThat(userCleanupIdentityDao.getAll()).hasSize(3);

      response = identities.queryParam("authId", freeAuthId).request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      response.close();
      assertThat(authIds(get(identities, JsonNode.class))).containsExactly(returningAuthId, heldEmailAuthId);

      // remove all
      response = identities.path("all").request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      response.close();
      assertThat(get(identities, JsonNode.class)).isEmpty();
      assertThat(userCleanupIdentityDao.getAll()).isEmpty();
   }

   @Test
   public void testDeletedUserRegistersAgain() throws InterruptedException {
      final User admin = userDao.getUserByEmail(USER);
      userLoginDao.userLoggedIn(admin.getId());

      // the identity never called the API, so the first call after the cleanup is the one that creates the user
      final User away = createOldUser("returning");
      final String email = away.getEmail();
      final String authId = "TEST:" + email;
      away.setAuthIds(Set.of(authId));
      userDao.updateUser(away.getId(), away);
      assertThat(userDao.getUserByAuthId(authId).getId()).isEqualTo(away.getId());
      assertThat(userLoginDao.getUsersLastLogins()).doesNotContainKey(away.getId());

      final WebTarget cleanup = client.target(adminUrl).path(USERS_CLEANUP_PATH);
      final Response response = cleanup.queryParam("monthsOld", 12).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      response.close();

      final AdminJob job = waitForJob(cleanup);
      assertThat(job.getState()).isEqualTo(AdminJob.State.FINISHED);
      assertThat(job.getMessage()).isNull();
      assertThat(job.getUsersDeleted()).isEqualTo(1);
      assertThat(job.getFailed()).isZero();
      assertThat(userDao.getUserById(away.getId())).isNull();
      assertThat(userDao.getUserByEmail(email)).isNull();
      assertThat(userDao.getUserByAuthId(authId)).isNull();

      // the person comes back with the same identity and the same email
      final Response login = request(client.target(basePath()).path("users/current"), email).buildGet().invoke();
      assertThat(login.getStatusInfo()).isEqualTo(Response.Status.OK);
      final JsonNode current = login.readEntity(JsonNode.class);

      final User registered = userDao.getUserByEmail(email);
      assertThat(registered).isNotNull();
      assertThat(registered.getId()).isNotEqualTo(away.getId());
      assertThat(registered.getAuthIds()).containsExactly(authId);
      assertThat(current.get("id").asText()).isEqualTo(registered.getId());
      assertThat(current.get("email").asText()).isEqualTo(email);

      // with a new demo organization
      assertThat(registered.getOrganizations()).hasSize(1);
      final Organization demo = organizationDao.getOrganizationById(registered.getOrganizations().iterator().next());
      assertThat(demo.getId()).isNotIn(organization1.getId(), organization2.getId());
      assertThat(userRoles(demo, registered)).isNotEmpty();
      assertThat(userLoginDao.getUsersLastLogins()).containsKey(registered.getId());
   }

   @Test
   public void testUsersCleanupIsOnlyForAdministrators() {
      final String email = nonAdminEmail();
      final String authId = "auth0|kept-" + UUID.randomUUID();
      final ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
      userCleanupIdentityDao.upsert(new UserCleanupIdentity(authId, "5aedf1030b4e0ec3f46502a1", "kept-" + UUID.randomUUID() + "@example.com", UserCleanupIdentity.State.FAILED, "refused", now, now));
      final User never = createOldUser("never");
      userLoginDao.userLoggedIn(userDao.getUserByEmail(USER).getId());
      final WebTarget cleanup = client.target(adminUrl).path(USERS_CLEANUP_PATH);

      final List<Invocation> invocations = new ArrayList<>();
      invocations.add(request(cleanup, email).buildGet());
      invocations.add(request(cleanup.queryParam("monthsOld", 12), email).buildPost(Entity.json("")));
      invocations.add(request(cleanup.path("preview").queryParam("monthsOld", 12), email).buildGet());
      invocations.add(request(cleanup.path("identities"), email).buildGet());
      invocations.add(request(cleanup.path("identities").queryParam("authId", authId), email).buildDelete());
      invocations.add(request(cleanup.path("identities").path("all"), email).buildDelete());

      invocations.forEach(invocation -> {
         final Response response = invocation.invoke();
         assertThat(response.getStatusInfo()).isEqualTo(Response.Status.FORBIDDEN);
         response.close();
      });

      // nothing has changed
      assertThat(get(cleanup, AdminJob.class).getState()).isEqualTo(AdminJob.State.NONE);
      assertThat(userCleanupIdentityDao.getAll()).extracting(UserCleanupIdentity::getAuthId).containsExactly(authId);
      assertThat(userDao.getUserById(never.getId())).isNotNull();
   }

   @Test
   public void testOrganizationsSearchAndPaging() {
      final User user = createUser("searched", organization2.getId());

      JsonNode page = get(client.target(organizationsUrl).queryParam("search", "adm1"), JsonNode.class);
      assertThat(codes(page)).containsExactly(CODE1);
      assertThat(page.get("totalCount").asInt()).isEqualTo(1);

      page = get(client.target(organizationsUrl).queryParam("search", "second admin"), JsonNode.class);
      assertThat(codes(page)).containsExactly(CODE2);

      page = get(client.target(organizationsUrl).queryParam("search", user.getEmail().toUpperCase()), JsonNode.class);
      assertThat(codes(page)).containsExactly(CODE2);

      page = get(client.target(organizationsUrl).queryParam("search", "ADM").queryParam("pageSize", 1), JsonNode.class);
      assertThat(page.get("organizations")).hasSize(1);
      assertThat(page.get("totalCount").asInt()).isEqualTo(2);
      final String firstCode = codes(page).get(0);

      page = get(client.target(organizationsUrl).queryParam("search", "ADM").queryParam("pageSize", 1).queryParam("page", 1), JsonNode.class);
      assertThat(page.get("organizations")).hasSize(1);
      assertThat(codes(page).get(0)).isNotEqualTo(firstCode);
   }

   @Test
   public void testOrganizationDetail() {
      final JsonNode detail = get(organizationTarget(organization1), JsonNode.class);

      assertThat(detail.get("organization").get("code").asText()).isEqualTo(CODE1);
      assertThat(detail.get("organization").get("permissions").get("users")).hasSize(1);
      assertThat(detail.get("info").get("usersCount").asInt()).isEqualTo(1);
      assertThat(detail.get("serviceLimits").get("serviceLevel").asText()).isEqualTo("FREE");

      final Response response = client.target(organizationsUrl).path("5aedf1030b4e0ec3f46502d8").request(MediaType.APPLICATION_JSON).buildGet().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.NOT_FOUND);
   }

   @Test
   public void testLicenses() {
      final WebTarget payments = organizationTarget(organization1).path("payments");
      final WebTarget limits = organizationTarget(organization1).path("serviceLimits");
      final long now = System.currentTimeMillis();

      assertThat(get(payments, new GenericType<List<Payment>>() {
      })).isEmpty();
      assertThat(get(limits, ServiceLimits.class).getServiceLevel()).isEqualTo(Payment.ServiceLevel.FREE);
      // fills the cache of the organization limits
      assertThat(getOrganizationLimits(organization1).getServiceLevel()).isEqualTo(Payment.ServiceLevel.FREE);

      // create
      final Payment payment = license(now - DAY, now + 30 * DAY, Payment.ServiceLevel.BASIC, 20);
      final Map<Payment.PaymentParam, Object> params = new HashMap<>();
      params.put(Payment.PaymentParam.MAX_CREATED_RECORDS, 1000);
      params.put(Payment.PaymentParam.MAX_VIEW_READ_RECORDS, 20000);
      params.put(Payment.PaymentParam.AUTOMATION_TIMEOUT, 9000);
      params.put(Payment.PaymentParam.FILE_SIZE_MB, 50);
      payment.setParams(params);

      Response response = payments.request(MediaType.APPLICATION_JSON).buildPost(Entity.json(payment)).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      final Payment created = response.readEntity(Payment.class);
      assertThat(created.getId()).isNotNull();
      assertThat(created.getState()).isEqualTo(Payment.PaymentState.PAID);
      assertThat(created.getUsers()).isEqualTo(20);
      assertThat(created.getParamInt(Payment.PaymentParam.MAX_CREATED_RECORDS, 0)).isEqualTo(1000);

      ServiceLimits serviceLimits = get(limits, ServiceLimits.class);
      assertThat(serviceLimits.getServiceLevel()).isEqualTo(Payment.ServiceLevel.BASIC);
      assertThat(serviceLimits.getUsers()).isEqualTo(20);
      assertThat(serviceLimits.getMaxCreatedRecords()).isEqualTo(1000);
      assertThat(serviceLimits.getMaxViewReadRecords()).isEqualTo(20000);
      assertThat(serviceLimits.getAutomationTimeout()).isEqualTo(9000);
      assertThat(serviceLimits.getFileSizeMb()).isEqualTo(50);
      assertThat(serviceLimits.getAuditDays()).isEqualTo(ServiceLimits.BASIC_LIMITS.getAuditDays());
      // the organization itself sees the new limits immediately
      assertThat(getOrganizationLimits(organization1)).isEqualTo(serviceLimits);

      final JsonNode detail = get(organizationTarget(organization1), JsonNode.class);
      assertThat(detail.get("info").get("serviceLevel").asText()).isEqualTo("BASIC");
      assertThat(detail.get("info").get("validUntil").asLong()).isEqualTo(now + 30 * DAY);

      // update
      created.setServiceLevel(Payment.ServiceLevel.CORPORATE);
      created.setUsers(150);
      created.setValidUntil(new Date(now + 60 * DAY));
      final Map<Payment.PaymentParam, Object> newParams = new HashMap<>();
      newParams.put(Payment.PaymentParam.MAX_CREATED_RECORDS, 2000);
      newParams.put(Payment.PaymentParam.PROJECTS, 500);
      newParams.put(Payment.PaymentParam.GROUPS, false);
      created.setParams(newParams);

      response = payments.path(created.getId()).request(MediaType.APPLICATION_JSON).buildPut(Entity.json(created)).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      final Payment updated = response.readEntity(Payment.class);
      assertThat(updated.getId()).isEqualTo(created.getId());
      assertThat(updated.getUsers()).isEqualTo(150);
      assertThat(updated.getPaymentId()).isEqualTo(created.getPaymentId());

      serviceLimits = get(limits, ServiceLimits.class);
      assertThat(serviceLimits.getServiceLevel()).isEqualTo(Payment.ServiceLevel.CORPORATE);
      assertThat(serviceLimits.getUsers()).isEqualTo(150);
      assertThat(serviceLimits.getProjects()).isEqualTo(500);
      assertThat(serviceLimits.isGroups()).isFalse();
      assertThat(serviceLimits.getMaxCreatedRecords()).isEqualTo(2000);
      assertThat(serviceLimits.getAutomationTimeout()).isEqualTo(ServiceLimits.BASIC_LIMITS.getAutomationTimeout());
      assertThat(serviceLimits.getValidUntil()).isEqualTo(new Date(now + 60 * DAY));
      assertThat(getOrganizationLimits(organization1)).isEqualTo(serviceLimits);

      assertThat(get(payments, new GenericType<List<Payment>>() {
      })).extracting(Payment::getId).containsExactly(created.getId());

      // invalid licenses
      response = payments.request(MediaType.APPLICATION_JSON).buildPost(Entity.json(license(now + DAY, now, Payment.ServiceLevel.BASIC, 5))).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      response = payments.request(MediaType.APPLICATION_JSON).buildPost(Entity.json(license(now, now + DAY, Payment.ServiceLevel.BASIC, 0))).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      response = payments.request(MediaType.APPLICATION_JSON).buildPost(Entity.json(license(now - DAY, now + 90 * DAY, Payment.ServiceLevel.BASIC, 5))).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);

      final Payment wrongLimit = license(now + 100 * DAY, now + 200 * DAY, Payment.ServiceLevel.BASIC, 5);
      wrongLimit.setParams(Map.of(Payment.PaymentParam.MAX_CREATED_RECORDS, -1));
      response = payments.request(MediaType.APPLICATION_JSON).buildPost(Entity.json(wrongLimit)).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
      assertThat(get(payments, new GenericType<List<Payment>>() {
      })).hasSize(1);

      // limits which can be switched off accept anything below one as unlimited
      newParams.put(Payment.PaymentParam.PROJECTS, 0);
      updated.setParams(newParams);
      response = payments.path(created.getId()).request(MediaType.APPLICATION_JSON).buildPut(Entity.json(updated)).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      assertThat(get(limits, ServiceLimits.class).getProjects()).isEqualTo(-1);

      // cancel
      updated.setState(Payment.PaymentState.CANCELED);
      response = payments.path(created.getId()).request(MediaType.APPLICATION_JSON).buildPut(Entity.json(updated)).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      assertThat(get(limits, ServiceLimits.class).getServiceLevel()).isEqualTo(Payment.ServiceLevel.FREE);
      assertThat(getOrganizationLimits(organization1).getServiceLevel()).isEqualTo(Payment.ServiceLevel.FREE);

      // delete
      response = payments.path(created.getId()).request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      assertThat(get(payments, new GenericType<List<Payment>>() {
      })).isEmpty();
      response = payments.path(created.getId()).request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.NOT_FOUND);

      // other organizations are not affected
      assertThat(get(organizationTarget(organization2).path("payments"), new GenericType<List<Payment>>() {
      })).isEmpty();
   }

   @Test
   public void testUsers() {
      final WebTarget users = organizationTarget(organization1).path("users");
      final User user = createUser("member");

      assertThat(get(users, new GenericType<List<User>>() {
      })).extracting(User::getEmail).containsExactly(USER);

      // search
      assertThat(get(client.target(adminUrl).path("users").queryParam("search", "MEMBER"), new GenericType<List<User>>() {
      })).extracting(User::getId).containsExactly(user.getId());
      assertThat(get(client.target(adminUrl).path("users").queryParam("search", "m"), new GenericType<List<User>>() {
      })).isEmpty();
      assertThat(get(client.target(adminUrl).path("users").queryParam("search", "nobody-like-this"), new GenericType<List<User>>() {
      })).isEmpty();

      // roles of a user outside of the organization cannot be set
      Response response = users.path(user.getId()).path("roles").request(MediaType.APPLICATION_JSON).buildPut(Entity.json(Set.of(new Role(RoleType.Read)))).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);

      // add
      response = users.path(user.getId()).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      assertThat(response.readEntity(User.class).getId()).isEqualTo(user.getId());

      assertThat(get(users, new GenericType<List<User>>() {
      })).extracting(User::getEmail).containsOnly(USER, user.getEmail());
      assertThat(userDao.getUserById(user.getId()).getOrganizations()).containsExactly(organization1.getId());
      assertThat(userRoles(organization1, user)).containsExactly(new Role(RoleType.Read));
      assertThat(userRoles(organization2, user)).isEmpty();

      // adding twice changes nothing
      response = users.path(user.getId()).request(MediaType.APPLICATION_JSON).buildPost(Entity.json("")).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      assertThat(get(users, new GenericType<List<User>>() {
      })).hasSize(2);

      // change rights
      final Set<Role> roles = Set.of(new Role(RoleType.Read), new Role(RoleType.Manage), new Role(RoleType.UserConfig, true));
      response = users.path(user.getId()).path("roles").request(MediaType.APPLICATION_JSON).buildPut(Entity.json(roles)).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      final Organization updated = response.readEntity(Organization.class);
      assertThat(updated.getPermissions().getUserPermissions()).contains(Permission.buildWithRoles(user.getId(), roles));
      assertThat(userRoles(organization1, user)).containsExactlyInAnyOrderElementsOf(roles);

      // remove
      response = users.path(user.getId()).request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      assertThat(get(users, new GenericType<List<User>>() {
      })).extracting(User::getEmail).containsExactly(USER);
      assertThat(userRoles(organization1, user)).isEmpty();

      // the account itself is kept
      final User storedUser = userDao.getUserById(user.getId());
      assertThat(storedUser).isNotNull();
      assertThat(storedUser.getOrganizations()).isEmpty();

      response = users.path(user.getId()).request(MediaType.APPLICATION_JSON).buildDelete().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.BAD_REQUEST);
   }

   @Test
   public void testAdminFlag() {
      final JsonNode admin = get(client.target(basePath()).path("users/current"), JsonNode.class);
      assertThat(admin.get("email").asText()).isEqualTo(USER);
      assertThat(admin.get("admin").asBoolean()).isTrue();

      final String email = nonAdminEmail();
      final Response response = client.target(basePath()).path("users/current").request(MediaType.APPLICATION_JSON).header(TEST_USER_HEADER, email).buildGet().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      final JsonNode user = response.readEntity(JsonNode.class);
      assertThat(user.get("email").asText()).isEqualTo(email);
      assertThat(user.get("admin").asBoolean()).isFalse();
   }

   @Test
   public void testNonAdminForbidden() {
      final String email = nonAdminEmail();
      final User user = createUser("victim");
      final String id = organization1.getId();
      final Entity<Payment> payment = Entity.json(license(System.currentTimeMillis(), System.currentTimeMillis() + DAY, Payment.ServiceLevel.BASIC, 5));
      final Entity<Set<Role>> roles = Entity.json(Set.of(new Role(RoleType.Manage)));
      final String paymentId = "5aedf1030b4e0ec3f46502d8";

      final List<Invocation> invocations = new ArrayList<>();
      invocations.add(request(client.target(organizationsUrl), email).buildGet());
      invocations.add(request(client.target(organizationsUrl).path(id), email).buildGet());
      invocations.add(request(client.target(organizationsUrl).path(id).path("serviceLimits"), email).buildGet());
      invocations.add(request(client.target(organizationsUrl).path(id).path("payments"), email).buildGet());
      invocations.add(request(client.target(organizationsUrl).path(id).path("payments"), email).buildPost(payment));
      invocations.add(request(client.target(organizationsUrl).path(id).path("payments").path(paymentId), email).buildPut(payment));
      invocations.add(request(client.target(organizationsUrl).path(id).path("payments").path(paymentId), email).buildDelete());
      invocations.add(request(client.target(organizationsUrl).path(id).path("users"), email).buildGet());
      invocations.add(request(client.target(organizationsUrl).path(id).path("users").path(user.getId()), email).buildPost(Entity.json("")));
      invocations.add(request(client.target(organizationsUrl).path(id).path("users").path(user.getId()), email).buildDelete());
      invocations.add(request(client.target(organizationsUrl).path(id).path("users").path(user.getId()).path("roles"), email).buildPut(roles));
      invocations.add(request(client.target(adminUrl).path("users").queryParam("search", "victim"), email).buildGet());

      invocations.forEach(invocation -> {
         final Response response = invocation.invoke();
         assertThat(response.getStatusInfo()).isEqualTo(Response.Status.FORBIDDEN);
         response.close();
      });

      // nothing has changed
      assertThat(userDao.getUserById(user.getId()).getOrganizations()).isEmpty();
      assertThat(userRoles(organization1, user)).isEmpty();
      assertThat(get(organizationTarget(organization1).path("payments"), new GenericType<List<Payment>>() {
      })).isEmpty();
   }

   private Invocation.Builder request(final WebTarget target, final String testUser) {
      return target.request(MediaType.APPLICATION_JSON).header(TEST_USER_HEADER, testUser);
   }

   private String nonAdminEmail() {
      return "nonadmin-" + UUID.randomUUID() + "@lumeer.io";
   }

   private User createUser(final String name, final String... organizationIds) {
      final User user = new User(name + "-" + UUID.randomUUID() + "@lumeer.io");
      user.setName(name);
      user.setOrganizations(Set.of(organizationIds));
      final User storedUser = userDao.createUser(user);

      for (final String organizationId : organizationIds) {
         final Organization organization = organizationDao.getOrganizationById(organizationId);
         organization.getPermissions().updateUserPermissions(Permission.buildWithRoles(storedUser.getId(), Set.of(new Role(RoleType.Read))));
         organizationDao.updateOrganization(organizationId, organization);
         workspaceCache.updateOrganization(organizationId, organization);
      }

      return storedUser;
   }

   /**
    * A user whose account is older than any protection period and who never logged in. The user never called the API,
    * a call would create a login record and a demo organization.
    */
   private User createOldUser(final String name, final String... organizationIds) {
      final User user = new User(name + "-" + UUID.randomUUID() + "@example.com");
      user.setId(new ObjectId(new Date(System.currentTimeMillis() - 1095 * DAY)).toHexString());
      user.setName(name);
      user.setOrganizations(Set.of(organizationIds));
      return userDao.createUser(user);
   }

   // the login records can be stored only with the current time otherwise
   private void createLogin(final User user, final long time) {
      ((MongoDatabase) systemDataStorage.getDatabase()).getCollection("userLogins").insertOne(new Document("userId", user.getId()).append("date", new Date(time)));
   }

   private AdminJob runningJob(final String name) {
      final AdminJob job = new AdminJob(name);
      job.setState(AdminJob.State.RUNNING);
      job.setStartedAt(System.currentTimeMillis());
      adminJobStore.save(job);
      return job;
   }

   private void finishJob(final AdminJob job) {
      job.setState(AdminJob.State.FINISHED);
      job.setFinishedAt(System.currentTimeMillis());
      adminJobStore.save(job);
   }

   private List<String> candidateIds(final JsonNode preview) {
      final List<String> ids = new ArrayList<>();
      preview.get("candidates").forEach(candidate -> ids.add(candidate.get("id").asText()));
      return ids;
   }

   private JsonNode candidate(final JsonNode preview, final String userId) {
      for (final JsonNode candidate : preview.get("candidates")) {
         if (candidate.get("id").asText().equals(userId)) {
            return candidate;
         }
      }
      throw new AssertionError("User " + userId + " is not among the candidates.");
   }

   private List<String> authIds(final JsonNode leftovers) {
      final List<String> ids = new ArrayList<>();
      leftovers.forEach(leftover -> ids.add(leftover.get("authId").asText()));
      return ids;
   }

   private JsonNode leftover(final JsonNode leftovers, final String authId) {
      for (final JsonNode leftover : leftovers) {
         if (leftover.get("authId").asText().equals(authId)) {
            return leftover;
         }
      }
      throw new AssertionError("Identity " + authId + " is not listed.");
   }

   private Payment license(final long start, final long validUntil, final Payment.ServiceLevel serviceLevel, final int users) {
      return new Payment(null, null, 0, null, new Date(start), new Date(validUntil), Payment.PaymentState.PAID, serviceLevel, users, "en", "EUR", null, null);
   }

   private Set<Role> userRoles(final Organization organization, final User user) {
      return organizationDao.getOrganizationById(organization.getId()).getPermissions().getUserPermissions().stream()
                            .filter(permission -> permission.getId().equals(user.getId()))
                            .flatMap(permission -> permission.getRoles().stream())
                            .collect(Collectors.toSet());
   }

   private ServiceLimits getOrganizationLimits(final Organization organization) {
      return get(client.target(organizationPath(organization)).path("serviceLimit"), ServiceLimits.class);
   }

   private WebTarget organizationTarget(final Organization organization) {
      return client.target(organizationsUrl).path(organization.getId());
   }

   /**
    * An organization nobody can read, so nobody has ever logged in to it and no whitelisted user protects it.
    */
   private Organization createAbandonedOrganization() {
      return createAbandonedOrganization("ADM3");
   }

   private Organization createAbandonedOrganization(final String code) {
      final Organization organization = new Organization();
      organization.setCode(code);
      organization.setPermissions(new Permissions());
      return organizationDao.createOrganization(organization);
   }

   private void createLicense(final Organization organization, final Payment payment) {
      final Response response = organizationTarget(organization).path("payments").request(MediaType.APPLICATION_JSON).buildPost(Entity.json(payment)).invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
   }

   private AdminJob waitForJob(final WebTarget target) throws InterruptedException {
      AdminJob job = get(target, AdminJob.class);
      for (int i = 0; i < 300 && job.getState() == AdminJob.State.RUNNING; i++) {
         Thread.sleep(100);
         job = get(target, AdminJob.class);
      }
      return job;
   }

   private List<String> codes(final JsonNode page) {
      final List<String> codes = new ArrayList<>();
      page.get("organizations").forEach(organization -> codes.add(organization.get("code").asText()));
      return codes;
   }

   private <T> T get(final WebTarget target, final Class<T> type) {
      final Response response = target.request(MediaType.APPLICATION_JSON).buildGet().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      return response.readEntity(type);
   }

   private <T> T get(final WebTarget target, final GenericType<T> type) {
      final Response response = target.request(MediaType.APPLICATION_JSON).buildGet().invoke();
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      return response.readEntity(type);
   }
}
