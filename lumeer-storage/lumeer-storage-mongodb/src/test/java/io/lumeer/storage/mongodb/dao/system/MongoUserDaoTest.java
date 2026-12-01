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
package io.lumeer.storage.mongodb.dao.system;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lumeer.api.model.Organization;
import io.lumeer.api.model.User;
import io.lumeer.storage.api.exception.StorageException;
import io.lumeer.storage.mongodb.MongoDbTestBase;
import io.lumeer.storage.mongodb.util.MongoFilters;

import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MongoUserDaoTest extends MongoDbTestBase {

   private static final String ORGANIZATION_ID = "596e3b86d412bc5a3caaa22a";
   private static final String ORGANIZATION_ID2 = "596e3b86d412bc5a3caaa22b";
   private static final String ORGANIZATION_ID3 = "596e3b86d412bc5a3caaa22c";

   private static final String ALL_GROUPS = "allGroups";
   private static final String ORGANIZATIONS = "organizations";
   private static final String LEGACY_AUTH_ID = "authId";
   private static final String AUTH_IDS = "authIds";
   private static final String AUTH_ID = "auth0|596e3b86d412bc5a3caaa001";
   private static final String AUTH_ID2 = "google-oauth2|100000000000000000001";

   private static final String USERNAME = "testUser";
   private static final String USERNAME2 = "testUser2";
   private static final String NOT_EXISTING_ID = "598323f5d412bc7a51b5a460";

   private static final String EMAIL = "user@email.com";
   private static final String[] GROUPS_ARRAY = { "group1", "group2", "group3" };
   private static final Set<String> GROUPS;

   static {
      GROUPS = new HashSet<>(Arrays.asList(GROUPS_ARRAY));
   }

   private MongoUserDao mongoUserDao;

   private Organization organization;
   private Organization organization2;

   @BeforeEach
   public void initUserDao() {
      organization = Mockito.mock(Organization.class);
      Mockito.when(organization.getId()).thenReturn(ORGANIZATION_ID);

      organization2 = Mockito.mock(Organization.class);
      Mockito.when(organization2.getId()).thenReturn(ORGANIZATION_ID2);

      mongoUserDao = new MongoUserDao();
      mongoUserDao.setDatabase(database);

      mongoUserDao.createUsersRepository();
      assertThat(database.listCollectionNames()).contains(mongoUserDao.databaseCollectionName());
   }

   @Test
   public void testDeleteRepository() {
      mongoUserDao.deleteUsersRepository();
      assertThat(database.listCollectionNames()).doesNotContain(mongoUserDao.databaseCollectionName());
   }

   @Test
   public void testCreateRepositoryIndexesAuthIds() {
      // creating the repository again, as every start of the application does, must not fail
      mongoUserDao.createUsersRepository();

      List<Document> indexes = rawUsers().listIndexes().into(new ArrayList<>());
      assertThat(indexes).extracting(index -> index.get("key", Document.class))
                         .contains(new Document(AUTH_IDS, 1), new Document(LEGACY_AUTH_ID, 1));
      assertThat(indexes).filteredOn(index -> index.get("key", Document.class).containsKey(AUTH_IDS) || index.get("key", Document.class).containsKey(LEGACY_AUTH_ID))
                         .allSatisfy(index -> assertThat(index.getBoolean("unique", false)).isFalse());
   }

   @Test
   public void testCreateUser() {
      User user = prepareUser();

      String id = mongoUserDao.createUser(user).getId();
      assertThat(id).isNotNull().isNotEmpty();
      assertThat(ObjectId.isValid(id)).isTrue();

      User storedUser = mongoUserDao.databaseCollection().find(MongoFilters.idFilter(id)).first();
      assertThat(storedUser).isNotNull();
      assertThat(storedUser.getEmail()).isEqualTo(user.getEmail());
      assertThat(storedUser.getName()).isEqualTo(user.getName());
   }

   @Test
   public void testCreateExistingUser() {
      mongoUserDao.createUser(prepareUser());

      assertThatThrownBy(() -> mongoUserDao.createUser(prepareUser()))
            .isInstanceOf(StorageException.class);
   }

   @Test
   public void testUpdateNameAndEmail() {
      User user = prepareUser();
      String id = mongoUserDao.createUser(user).getId();
      assertThat(id).isNotNull().isNotEmpty();

      String anotherMail = "someother@email.com";
      user.setName(USERNAME2);
      user.setEmail(anotherMail);
      String id2 = mongoUserDao.updateUser(id, user).getId();
      assertThat(id).isEqualTo(id2);

      User storedUser = mongoUserDao.databaseCollection().find(MongoFilters.idFilter(id)).first();
      assertThat(storedUser).isNotNull();
      assertThat(storedUser.getEmail()).isEqualTo(anotherMail);
      assertThat(storedUser.getName()).isEqualTo(USERNAME2);
   }

   @Test
   public void testUpdateUserExistingUsername() {
      User user = prepareUser();
      mongoUserDao.createUser(user);

      User user2 = new User("someother@email.com");
      user2.setName(USERNAME2);
      User returned = mongoUserDao.createUser(user2);

      returned.setEmail(EMAIL);
      assertThatThrownBy(() -> mongoUserDao.updateUser(returned.getId(), returned))
            .isInstanceOf(StorageException.class);
   }

   @Test
   public void testDeleteUser() {
      String id = mongoUserDao.createUser(prepareUser()).getId();

      User storedUser = mongoUserDao.databaseCollection().find(MongoFilters.idFilter(id)).first();
      assertThat(storedUser).isNotNull();

      mongoUserDao.deleteUser(id);
      storedUser = mongoUserDao.databaseCollection().find(MongoFilters.idFilter(id)).first();
      assertThat(storedUser).isNull();
   }

   @Test
   public void testDeleteUserNotExisting() {
      assertThatThrownBy(() -> mongoUserDao.deleteUser(NOT_EXISTING_ID))
            .isInstanceOf(StorageException.class);
   }

   @Test
   public void testGetUserByEmail() {
      User user = mongoUserDao.createUser(prepareUser());

      User storedUser = mongoUserDao.getUserByEmail(user.getEmail());
      assertThat(storedUser).isNotNull();
   }

   @Test
   public void testGetUserById() {
      User user = mongoUserDao.createUser(prepareUser());

      User storedUser = mongoUserDao.getUserById(user.getId());
      assertThat(storedUser).isNotNull();
   }

   @Test
   public void testGetUserByUsernameNotExisting() {
      User storedUser = mongoUserDao.getUserByEmail(EMAIL);
      assertThat(storedUser).isNull();
   }

   @Test
   public void testGetAllUsers() {
      User user = prepareUser();
      user = mongoUserDao.createUser(user);

      User user2 = prepareUser();
      user2.setName(USERNAME2);
      user2.setEmail("someother@email.com");
      user2 = mongoUserDao.createUser(user2);

      List<User> users = mongoUserDao.getAllUsers(organization.getId());
      assertThat(users).isNotNull()
                       .extracting(User::getId).containsOnly(user.getId(), user2.getId());
   }

   @Test
   public void testGetAllUsersEmpty() {
      List<User> users = mongoUserDao.getAllUsers(organization.getId());
      assertThat(users).isEmpty();
   }
   @Test
   public void testRemoveOrganizationKeepsExistingOne() {
      User user = prepareUser();
      user.setOrganizations(Set.of(ORGANIZATION_ID, ORGANIZATION_ID2));
      String id = mongoUserDao.createUser(user).getId();

      mongoUserDao.removeOrganization(ORGANIZATION_ID);

      assertThat(mongoUserDao.getUserById(id).getOrganizations()).containsOnly(ORGANIZATION_ID2);
   }

   @Test
   public void testRemoveOrganizationOnlyDeletedOne() {
      String id = mongoUserDao.createUser(prepareUser()).getId();

      mongoUserDao.removeOrganization(ORGANIZATION_ID);

      assertThat(mongoUserDao.getUserById(id).getOrganizations()).isEmpty();
      assertThat(rawUser(id).getList(ORGANIZATIONS, String.class)).isEmpty();
   }

   @Test
   public void testRemoveOrganizationLegacyAllGroups() {
      String id = insertRawUser(EMAIL, new Document(ALL_GROUPS, List.of(legacyGroup(ORGANIZATION_ID), legacyGroup(ORGANIZATION_ID2))));

      mongoUserDao.removeOrganization(ORGANIZATION_ID);

      assertThat(rawUser(id).getList(ALL_GROUPS, Document.class)).extracting(group -> group.getString("organizationId")).containsOnly(ORGANIZATION_ID2);
      assertThat(mongoUserDao.getUserById(id).getOrganizations()).containsOnly(ORGANIZATION_ID2);
      assertThat(mongoUserDao.getAllUsers(ORGANIZATION_ID)).isEmpty();
   }

   @Test
   public void testRemoveOrganizationNullOrMissingOrganizations() {
      String nullId = insertRawUser(EMAIL, new Document(ORGANIZATIONS, null));
      String missingId = insertRawUser("missing@example.com", new Document());
      String nullGroupsId = insertRawUser("nullgroups@example.com", new Document(ALL_GROUPS, null));
      Document nullBefore = rawUser(nullId);
      Document missingBefore = rawUser(missingId);
      Document nullGroupsBefore = rawUser(nullGroupsId);

      mongoUserDao.removeOrganization(ORGANIZATION_ID);

      assertThat(rawUser(nullId)).isEqualTo(nullBefore);
      assertThat(rawUser(missingId)).isEqualTo(missingBefore);
      assertThat(rawUser(nullGroupsId)).isEqualTo(nullGroupsBefore);
   }

   @Test
   public void testRemoveOrganizationUsersWithoutIdNotModified() {
      User user = prepareUser();
      user.setOrganizations(Set.of(ORGANIZATION_ID2));
      String id = mongoUserDao.createUser(user).getId();
      String legacyId = insertRawUser("legacy@example.com", new Document(ALL_GROUPS, List.of(legacyGroup(ORGANIZATION_ID2))));
      Document before = rawUser(id);
      Document legacyBefore = rawUser(legacyId);

      mongoUserDao.removeOrganization(ORGANIZATION_ID);

      assertThat(rawUser(id)).isEqualTo(before);
      assertThat(rawUser(legacyId)).isEqualTo(legacyBefore);
   }

   @Test
   public void testRemoveOrganizationDoesNotRecreateDeletedUser() {
      String id = mongoUserDao.createUser(prepareUser()).getId();
      mongoUserDao.deleteUser(id);

      mongoUserDao.removeOrganization(ORGANIZATION_ID);
      mongoUserDao.removeOrganizationsAndConvertLegacy(Set.of(ORGANIZATION_ID));

      assertThat(rawUsers().countDocuments()).isZero();
   }

   @Test
   public void testRemoveOrganizationsAndConvertLegacy() {
      List<Document> groups = new ArrayList<>(List.of(legacyGroup(ORGANIZATION_ID), legacyGroup(ORGANIZATION_ID2)));
      groups.add(new Document("organizationId", null));
      groups.add(new Document("groups", List.of("group1")));
      String id = insertRawUser(EMAIL, new Document(ALL_GROUPS, groups).append(ORGANIZATIONS, List.of(ORGANIZATION_ID3)));
      assertThat(mongoUserDao.getUserById(id).getOrganizations()).containsOnly(ORGANIZATION_ID, ORGANIZATION_ID2, null);

      long modified = mongoUserDao.removeOrganizationsAndConvertLegacy(Set.of(ORGANIZATION_ID));

      assertThat(modified).isEqualTo(1);
      Document stored = rawUser(id);
      assertThat(stored.containsKey(ALL_GROUPS)).isFalse();
      assertThat(stored.getList(ORGANIZATIONS, String.class)).containsOnly(ORGANIZATION_ID2);
      assertThat(stored.getString("email")).isEqualTo(EMAIL);
      assertThat(mongoUserDao.getUserById(id).getOrganizations()).containsOnly(ORGANIZATION_ID2);
   }

   @Test
   public void testConvertLegacyWithoutRemovedOrganizationsReadsTheSame() {
      String id = insertRawUser(EMAIL, new Document(ALL_GROUPS, List.of(legacyGroup(ORGANIZATION_ID), legacyGroup(ORGANIZATION_ID2), legacyGroup(ORGANIZATION_ID))));
      Set<String> before = mongoUserDao.getUserById(id).getOrganizations();

      long modified = mongoUserDao.removeOrganizationsAndConvertLegacy(Set.of());

      assertThat(modified).isEqualTo(1);
      assertThat(rawUser(id).containsKey(ALL_GROUPS)).isFalse();
      assertThat(rawUser(id).getList(ORGANIZATIONS, String.class)).containsExactlyInAnyOrder(ORGANIZATION_ID, ORGANIZATION_ID2);
      assertThat(mongoUserDao.getUserById(id).getOrganizations()).isEqualTo(before);
   }

   @Test
   public void testConvertLegacyEmptyAllGroupsIgnoresOrganizations() {
      String emptyId = insertRawUser(EMAIL, new Document(ALL_GROUPS, List.of()).append(ORGANIZATIONS, List.of(ORGANIZATION_ID2)));
      String nullId = insertRawUser("nullgroups@example.com", new Document(ALL_GROUPS, null).append(ORGANIZATIONS, List.of(ORGANIZATION_ID2)));
      assertThat(mongoUserDao.getUserById(emptyId).getOrganizations()).isEmpty();
      assertThat(mongoUserDao.getUserById(nullId).getOrganizations()).isEmpty();

      long modified = mongoUserDao.removeOrganizationsAndConvertLegacy(Set.of(ORGANIZATION_ID));

      assertThat(modified).isEqualTo(2);
      for (String id : List.of(emptyId, nullId)) {
         assertThat(rawUser(id).containsKey(ALL_GROUPS)).isFalse();
         assertThat(rawUser(id).getList(ORGANIZATIONS, String.class)).isEmpty();
         assertThat(mongoUserDao.getUserById(id).getOrganizations()).isEmpty();
      }
   }

   @Test
   public void testRemoveOrganizationsAndConvertLegacyCountsEveryUserOnce() {
      String legacyId = insertRawUser("legacy@example.com", new Document(ALL_GROUPS, List.of(legacyGroup(ORGANIZATION_ID), legacyGroup(ORGANIZATION_ID3))));
      User holder = prepareUser("holder@example.com");
      holder.setOrganizations(Set.of(ORGANIZATION_ID, ORGANIZATION_ID2, ORGANIZATION_ID3));
      String holderId = mongoUserDao.createUser(holder).getId();
      User other = prepareUser("other@example.com");
      other.setOrganizations(Set.of(ORGANIZATION_ID2));
      String otherId = mongoUserDao.createUser(other).getId();
      String nullId = insertRawUser("null@example.com", new Document(ORGANIZATIONS, null));
      Document otherBefore = rawUser(otherId);
      Document nullBefore = rawUser(nullId);

      long modified = mongoUserDao.removeOrganizationsAndConvertLegacy(Set.of(ORGANIZATION_ID, ORGANIZATION_ID3));

      assertThat(modified).isEqualTo(2);
      assertThat(mongoUserDao.getUserById(legacyId).getOrganizations()).isEmpty();
      assertThat(mongoUserDao.getUserById(holderId).getOrganizations()).containsOnly(ORGANIZATION_ID2);
      assertThat(rawUser(otherId)).isEqualTo(otherBefore);
      assertThat(rawUser(nullId)).isEqualTo(nullBefore);
      assertThat(mongoUserDao.removeOrganizationsAndConvertLegacy(Set.of(ORGANIZATION_ID, ORGANIZATION_ID3))).isZero();
   }

   @Test
   public void testGetReferencedOrganizationIds() {
      mongoUserDao.createUser(prepareUser());
      insertRawUser("legacy@example.com", new Document(ALL_GROUPS, List.of(legacyGroup(ORGANIZATION_ID2), new Document("organizationId", null))));
      insertRawUser("null@example.com", new Document(ORGANIZATIONS, null));
      insertRawUser("missing@example.com", new Document());
      insertRawUser("nullgroups@example.com", new Document(ALL_GROUPS, null));

      assertThat(mongoUserDao.getReferencedOrganizationIds()).containsOnly(ORGANIZATION_ID, ORGANIZATION_ID2);
   }

   @Test
   public void testGetReferencedOrganizationIdsEmpty() {
      assertThat(mongoUserDao.getReferencedOrganizationIds()).isEmpty();
   }

   @Test
   public void testSweepDoesNotStripOrganizationCreatedAfterReferencesWereRead() {
      User user = prepareUser();
      user.setOrganizations(Set.of(ORGANIZATION_ID, ORGANIZATION_ID2));
      String id = mongoUserDao.createUser(user).getId();

      Set<String> referenced = mongoUserDao.getReferencedOrganizationIds();
      // an organization is created and joined after the references were read
      user.setOrganizations(Set.of(ORGANIZATION_ID, ORGANIZATION_ID2, ORGANIZATION_ID3));
      mongoUserDao.updateUser(id, user);
      Set<String> existing = Set.of(ORGANIZATION_ID2, ORGANIZATION_ID3);

      Set<String> missing = new HashSet<>(referenced);
      missing.removeAll(existing);
      mongoUserDao.removeOrganizationsAndConvertLegacy(missing);

      assertThat(mongoUserDao.getUserById(id).getOrganizations()).containsOnly(ORGANIZATION_ID2, ORGANIZATION_ID3);
   }

   @Test
   public void testDeleteUserWithoutOrganizations() {
      User user = prepareUser();
      user.setOrganizations(Set.of());
      String id = mongoUserDao.createUser(user).getId();

      assertThat(mongoUserDao.deleteUserWithoutOrganizations(id)).isTrue();
      assertThat(rawUser(id)).isNull();
   }

   @Test
   public void testDeleteUserWithoutOrganizationsKeepsMember() {
      String id = mongoUserDao.createUser(prepareUser()).getId();

      assertThat(mongoUserDao.deleteUserWithoutOrganizations(id)).isFalse();
      assertThat(rawUser(id)).isNotNull();
   }

   @Test
   public void testDeleteUserWithoutOrganizationsKeepsListWithNull() {
      String nullOnlyId = insertRawUser("nullonly@example.com", new Document(ORGANIZATIONS, Arrays.asList((String) null)));
      String nullFirstId = insertRawUser("nullfirst@example.com", new Document(ORGANIZATIONS, Arrays.asList(null, ORGANIZATION_ID)));

      assertThat(mongoUserDao.deleteUserWithoutOrganizations(nullOnlyId)).isFalse();
      assertThat(mongoUserDao.deleteUserWithoutOrganizations(nullFirstId)).isFalse();
      assertThat(rawUsers().countDocuments()).isEqualTo(2);
   }

   @Test
   public void testDeleteUserWithoutOrganizationsMissingOrNullField() {
      String missingId = insertRawUser("missing@example.com", new Document());
      String nullId = insertRawUser("null@example.com", new Document(ORGANIZATIONS, null));

      assertThat(mongoUserDao.deleteUserWithoutOrganizations(missingId)).isTrue();
      assertThat(mongoUserDao.deleteUserWithoutOrganizations(nullId)).isTrue();
      assertThat(rawUsers().countDocuments()).isZero();
   }

   @Test
   public void testDeleteUserWithoutOrganizationsKeepsLegacyUser() {
      String legacyId = insertRawUser("legacy@example.com", new Document(ALL_GROUPS, List.of(legacyGroup(ORGANIZATION_ID))));
      String emptyId = insertRawUser("empty@example.com", new Document(ALL_GROUPS, List.of()));
      String nullId = insertRawUser("null@example.com", new Document(ALL_GROUPS, null).append(ORGANIZATIONS, List.of()));

      assertThat(mongoUserDao.deleteUserWithoutOrganizations(legacyId)).isFalse();
      assertThat(mongoUserDao.deleteUserWithoutOrganizations(emptyId)).isFalse();
      assertThat(mongoUserDao.deleteUserWithoutOrganizations(nullId)).isFalse();
      assertThat(rawUsers().countDocuments()).isEqualTo(3);
   }

   @Test
   public void testDeleteUserWithoutOrganizationsNotExisting() {
      String id = mongoUserDao.createUser(prepareUser()).getId();

      assertThat(mongoUserDao.deleteUserWithoutOrganizations(NOT_EXISTING_ID)).isFalse();
      assertThat(mongoUserDao.deleteUserWithoutOrganizations("not-an-object-id")).isFalse();
      assertThat(mongoUserDao.deleteUserWithoutOrganizations(null)).isFalse();
      assertThat(rawUser(id)).isNotNull();
   }

   @Test
   public void testExistsUserWithAuthId() {
      User user = prepareUser();
      user.setAuthIds(Set.of(AUTH_ID));
      mongoUserDao.createUser(user);
      insertRawUser("legacy@example.com", new Document(LEGACY_AUTH_ID, AUTH_ID2));

      assertThat(mongoUserDao.existsUserWithAuthId(AUTH_ID)).isTrue();
      assertThat(mongoUserDao.existsUserWithAuthId(AUTH_ID2)).isTrue();
      assertThat(mongoUserDao.existsUserWithAuthId("auth0|unknown")).isFalse();
   }

   @Test
   public void testExistsUserWithAuthIdNullOrBlank() {
      insertRawUser("missing@example.com", new Document());
      insertRawUser("null@example.com", new Document(AUTH_IDS, null).append(LEGACY_AUTH_ID, null));
      insertRawUser("blank@example.com", new Document(AUTH_IDS, List.of("", " ")).append(LEGACY_AUTH_ID, ""));
      // the existing lookup is why the new one must refuse these values
      assertThat(mongoUserDao.getUserByAuthId(null)).isNotNull();

      assertThat(mongoUserDao.existsUserWithAuthId(null)).isFalse();
      assertThat(mongoUserDao.existsUserWithAuthId("")).isFalse();
      assertThat(mongoUserDao.existsUserWithAuthId(" ")).isFalse();
   }

   @Test
   public void testExistsUserWithEmail() {
      mongoUserDao.createUser(prepareUser("Mixed.Case@Example.com"));

      assertThat(mongoUserDao.existsUserWithEmail("mixed.case@example.com")).isTrue();
      assertThat(mongoUserDao.existsUserWithEmail("mixedxcase@example.com")).isFalse();
      assertThat(mongoUserDao.existsUserWithEmail("case@example.com")).isFalse();
      assertThat(mongoUserDao.existsUserWithEmail("mixed.case@example.com.org")).isFalse();
   }

   @Test
   public void testExistsUserWithEmailNullOrBlank() {
      insertRawUser(null, new Document());
      insertRawUser("", new Document());

      assertThat(mongoUserDao.existsUserWithEmail(null)).isFalse();
      assertThat(mongoUserDao.existsUserWithEmail("")).isFalse();
      assertThat(mongoUserDao.existsUserWithEmail("  ")).isFalse();
   }

   @Test
   public void testGetUserAuthIds() {
      String bothId = insertRawUser(EMAIL, new Document(AUTH_IDS, Arrays.asList(AUTH_ID, null, " ")).append(LEGACY_AUTH_ID, AUTH_ID2));
      String legacyId = insertRawUser("legacy@example.com", new Document(LEGACY_AUTH_ID, AUTH_ID2));
      String noneId = insertRawUser("none@example.com", new Document(AUTH_IDS, null).append(LEGACY_AUTH_ID, ""));

      assertThat(mongoUserDao.getUserAuthIds(bothId)).containsOnly(AUTH_ID, AUTH_ID2);
      assertThat(mongoUserDao.getUserAuthIds(legacyId)).containsOnly(AUTH_ID2);
      assertThat(mongoUserDao.getUserAuthIds(noneId)).isEmpty();
      assertThat(mongoUserDao.getUserAuthIds(NOT_EXISTING_ID)).isEmpty();
      assertThat(mongoUserDao.getUserAuthIds("not-an-object-id")).isEmpty();
      // the codec does not read the legacy field
      assertThat(mongoUserDao.getUserById(legacyId).getAuthIds()).isEmpty();
   }

   private MongoCollection<Document> rawUsers() {
      return database.getCollection(mongoUserDao.databaseCollectionName());
   }

   private String insertRawUser(final String email, final Document fields) {
      ObjectId id = new ObjectId();
      Document document = new Document("_id", id).append("name", USERNAME).append("email", email);
      document.putAll(fields);
      rawUsers().insertOne(document);
      return id.toHexString();
   }

   private Document rawUser(final String id) {
      return rawUsers().find(MongoFilters.idFilter(id)).first();
   }

   private Document legacyGroup(final String organizationId) {
      return new Document("organizationId", organizationId).append("groups", List.of("group1"));
   }

   private User prepareUser() {
      return prepareUser(EMAIL);
   }

   private User prepareUser(String email) {
      User user = new User(email);
      user.setName(USERNAME);
      user.setOrganizations(Collections.singleton(organization.getId()));
      return user;
   }

}
