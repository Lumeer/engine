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

import io.lumeer.api.model.*;
import io.lumeer.core.WorkspaceKeeper;
import io.lumeer.core.auth.AuthenticatedUser;
import io.lumeer.core.auth.PermissionsChecker;
import io.lumeer.core.exception.NoDocumentPermissionException;
import io.lumeer.core.exception.NoResourcePermissionException;
import io.lumeer.engine.IntegrationTestBase;
import io.lumeer.engine.api.data.DataDocument;
import io.lumeer.engine.api.event.RemoveDocument;
import io.lumeer.storage.api.dao.*;
import io.lumeer.storage.api.exception.ResourceNotFoundException;

import org.assertj.core.api.SoftAssertions;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import jakarta.inject.Inject;

import static org.assertj.core.api.Assertions.*;

@ExtendWith(ArquillianExtension.class)
public class DocumentFacadeIT extends IntegrationTestBase {

   private static final String ORGANIZATION_CODE = "TORG";
   private static final String PROJECT_CODE = "TPROJ";

   private static final String COLLECTION_NAME = "Testing collection";
   private static final String COLLECTION_ICON = "fa-eye";
   private static final String COLLECTION_COLOR = "#00ee00";

   private static final String USER = AuthenticatedUser.DEFAULT_EMAIL;
   private static final String GROUP = "testGroup";
   private User user;
   private Group group;

   private static final String KEY1 = "A";
   private static final String KEY2 = "B";
   private static final String KEY3 = "C";
   private static final String KEY4 = "D";
   private static final String KEY5 = "E";
   private static final String VALUE1 = "firstValue";
   private static final String VALUE2 = "secondValue";
   private static final String VALUE3 = "34";
   private static final String VALUE4 = "34.5";
   private static final String VALUE5 = "34.3E410";

   @Inject
   private DocumentFacade documentFacade;

   @Inject
   private CollectionFacade collectionFacade;

   @Inject
   private FileAttachmentFacade fileAttachmentFacade;

   @Inject
   private FavoriteItemDao favoriteItemDao;

   @Inject
   private DataDao dataDao;

   @Inject
   private CollectionDao collectionDao;

   @Inject
   private DocumentDao documentDao;

   @Inject
   private OrganizationDao organizationDao;

   @Inject
   private ProjectDao projectDao;

   @Inject
   private UserDao userDao;

   @Inject
   private GroupDao groupDao;

   @Inject
   private ResourceCommentFacade resourceCommentFacade;

   @Inject
   private WorkspaceKeeper workspaceKeeper;

   @Inject
   private PermissionsChecker permissionsChecker;

   @Inject
   private FileAttachmentDao fileAttachmentDao;

   private Collection collection;
   private Collection taskCollection;

   @BeforeEach
   public void configureCollection() {
      User user = new User(USER);
      this.user = userDao.createUser(user);

      Organization organization = new Organization();
      organization.setCode(ORGANIZATION_CODE);
      organization.setPermissions(new Permissions());
      Organization storedOrganization = organizationDao.createOrganization(organization);

      workspaceKeeper.setOrganization(storedOrganization);

      projectDao.setOrganization(storedOrganization);
      groupDao.setOrganization(storedOrganization);
      group = groupDao.createGroup(new Group(GROUP, Collections.singletonList(user.getId())));
      user.setOrganizations(Collections.singleton(storedOrganization.getId()));
      this.user = userDao.updateUser(user.getId(), user);

      Permissions organizationPermissions = new Permissions();
      Permission userPermission = Permission.buildWithRoles(this.user.getId(), Collections.singleton(new Role(RoleType.Read)));
      organizationPermissions.updateUserPermissions(userPermission);
      storedOrganization.setPermissions(organizationPermissions);
      organizationDao.updateOrganization(storedOrganization.getId(), storedOrganization, storedOrganization);

      Project project = new Project();
      project.setCode(PROJECT_CODE);

      Permissions projectPermissions = new Permissions();
      projectPermissions.updateUserPermissions(userPermission);
      project.setPermissions(projectPermissions);
      Project storedProject = projectDao.createProject(project);

      workspaceKeeper.setProject(storedProject);

      collectionDao.setProject(storedProject);
      collectionDao.createRepository(storedProject);

      Permissions collectionPermissions = new Permissions();
      collectionPermissions.updateUserPermissions(new Permission(this.user.getId(), Collections.singleton(new Role(RoleType.Read))));
      Collection collection = new Collection("123456789", COLLECTION_NAME, COLLECTION_ICON, COLLECTION_COLOR, collectionPermissions);
      collection.setLastAttributeNum(0);
      this.collection = collectionDao.createCollection(collection);

      Collection taskCollection = new Collection("abcdefghi", COLLECTION_NAME + "_task", COLLECTION_ICON, COLLECTION_COLOR, collectionPermissions);
      DataDocument purposeMetadata = new DataDocument(CollectionPurpose.META_ASSIGNEE_ATTRIBUTE_ID, KEY1);
      CollectionPurpose taskPurpose = new CollectionPurpose(CollectionPurposeType.Tasks, purposeMetadata);
      taskCollection.setPurpose(taskPurpose);
      taskCollection.setLastAttributeNum(0);
      taskCollection.setAttributes(Collections.singleton(new Attribute(KEY1)));
      this.taskCollection = collectionDao.createCollection(taskCollection);

      permissionsChecker.getPermissionAdapter().invalidateUserCache();
   }

   private Collection createCollection(final String name) {
      Permissions collectionPermissions = new Permissions();
      collectionPermissions.updateUserPermissions(new Permission(this.user.getId(),
         Set.of(
            Role.of(RoleType.Read), Role.of(RoleType.DataWrite), Role.of(RoleType.DataContribute), Role.of(RoleType.DataRead),
            Role.of(RoleType.Manage), Role.of(RoleType.DataDelete), Role.of(RoleType.CommentContribute)
         ))
      );
      Collection collection = new Collection(String.valueOf(name.hashCode()), name, COLLECTION_ICON, COLLECTION_COLOR, collectionPermissions);
      var a1 = new Attribute("a1");
      a1.setName("Col1");
      collection.setAttributes(Set.of(a1));
      collection.setLastAttributeNum(1);

      return collectionDao.createCollection(collection);
   }

   private Document createDocument(final Collection collection, final Document document) {
      return documentFacade.createDocument(collection.getId(), document);
   }

   private Document prepareDocument() {
      DataDocument data = new DataDocument()
            .append(KEY1, VALUE1)
            .append(KEY2, VALUE2)
            .append(KEY3, VALUE3)
            .append(KEY4, VALUE4)
            .append(KEY5, VALUE5);

      return new Document(data);
   }

   private Document createDocument() {
      return documentFacade.createDocument(collection.getId(), prepareDocument());
   }

   @Test
   public void testCreateDocument() {
      Collection storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(0);
      assertThat(storedCollection.getAttributes()).extracting(Attribute::getName).isEmpty();

      Document document = prepareDocument();

      ZonedDateTime beforeTime = ZonedDateTime.now();

      assertThatThrownBy(() -> documentFacade.createDocument(collection.getId(), document))
            .isInstanceOf(NoResourcePermissionException.class);

      setCollectionGroupRoles(storedCollection, Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));

      String id = documentFacade.createDocument(collection.getId(), document).getId();
      assertThat(id).isNotNull();

      Document storedDocument = documentDao.getDocumentById(id);
      assertThat(storedDocument).isNotNull();

      SoftAssertions assertions = new SoftAssertions();
      assertions.assertThat(storedDocument.getId()).isEqualTo(id);
      assertions.assertThat(storedDocument.getCollectionId()).isEqualTo(collection.getId());
      assertions.assertThat(storedDocument.getCreatedBy()).isEqualTo(this.user.getId());
      assertions.assertThat(storedDocument.getCreationDate()).isAfterOrEqualTo(beforeTime).isBeforeOrEqualTo(ZonedDateTime.now());
      assertions.assertThat(storedDocument.getUpdatedBy()).isNull();
      assertions.assertThat(storedDocument.getUpdateDate()).isNull();
      assertions.assertThat(storedDocument.getData()).isNull();
      assertions.assertAll();

      DataDocument storedData = dataDao.getData(collection.getId(), id);
      assertThat(storedData).isNotNull();
      assertThat(storedData).containsEntry(KEY1, VALUE1);
      assertThat(storedData).containsEntry(KEY2, VALUE2);
      assertThat(storedData.get(KEY3)).isInstanceOf(Long.class);
      assertThat(storedData.get(KEY4)).isInstanceOf(BigDecimal.class);
      assertThat(storedData.get(KEY5)).isInstanceOf(BigDecimal.class);

      storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(1);
   }

   @Test
   public void testDeleteDocumentsById() {
      final var c1 = createCollection("c1");
      final var c2 = createCollection("c2");

      final var d11 = createDocument(c1, new Document(new DataDocument("a1", "v11")));
      final var d12 = createDocument(c1, new Document(new DataDocument("a1", "v12")));
      final var d21 = createDocument(c2, new Document(new DataDocument("a1", "v21")));
      final var d22 = createDocument(c2, new Document(new DataDocument("a1", "v22")));

      // make sure data were written too
      assertThat(dataDao.getData(c1.getId(), d11.getId()).getString("a1")).isEqualTo("v11");

      // add comment on d11
      final var comment = new ResourceComment("comment1", null);
      comment.setResourceType(ResourceType.DOCUMENT);
      comment.setResourceId(d11.getId());
      resourceCommentFacade.createResourceComment(comment);

      // add d11 as favorite document
      favoriteItemDao.addFavoriteDocument(user.getId(), workspaceKeeper.getProjectId(), c1.getId(), d11.getId());

      final var fileAttachment = new FileAttachment(workspaceKeeper.getOrganizationId(), workspaceKeeper.getProjectId(), c1.getId(), d11.getId(), "a1", "file1.txt", "file1.txtsfadfadsf", FileAttachment.AttachmentType.DOCUMENT);
      fileAttachmentFacade.createFileAttachment(fileAttachment);

      documentFacade.deleteDocuments(Set.of(d11.getId(), d22.getId()));

      // make sure the documents were deleted
      assertThat(documentDao.getDocumentsByCollection(c1.getId()).stream().map(Document::getId)).containsExactlyInAnyOrder(d12.getId());
      assertThat(documentDao.getDocumentsByCollection(c2.getId()).stream().map(Document::getId)).containsExactlyInAnyOrder(d21.getId());

      // make sure comments were deleted as well
      assertThat(resourceCommentFacade.getCommentsCountByParent(ResourceType.DOCUMENT, c1.getId())).isEmpty();

      // make sure favorite document was removed
      assertThat(favoriteItemDao.getFavoriteDocumentIds(user.getId(), workspaceKeeper.getProjectId())).isEmpty();

      // file attachment is kept for a revert of the deletion (removed later together with the expired audit records)
      // (the facade hides attachments of deleted documents, so check the storage)
      assertThat(fileAttachmentDao.findAllFileAttachments(workspaceKeeper.getOrganization().get(), workspaceKeeper.getProject().get(), c1.getId(), d11.getId(), FileAttachment.AttachmentType.DOCUMENT)).hasSize(1);
   }

   @Test
   public void testDuplicateDocuments() {
      Collection storedCollection = collectionFacade.getCollection(collection.getId());

      final List<Document> documents = IntStream.range(0, 10).mapToObj(i -> {
         var doc = prepareDocument();
         doc.getData().append("sample", i);
         return doc;
      }).collect(Collectors.toList());

      setCollectionGroupRoles(storedCollection, Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));

      var createdDocuments = documentFacade.createDocuments(storedCollection.getId(), documents, false);
      var duplicatedDocuments = documentFacade.duplicateDocuments(storedCollection.getId(), createdDocuments.stream().map(Document::getId).collect(Collectors.toList()));

      var originalIds = createdDocuments.stream().map(Document::getId).collect(Collectors.toList());
      assertThat(duplicatedDocuments.stream().map(Document::getId).collect(Collectors.toSet())).hasSize(10);

      var newIds = duplicatedDocuments.stream().map(d -> d.getMetaData().getString(Document.META_ORIGINAL_DOCUMENT_ID)).collect(Collectors.toList());
      assertThat(newIds).containsExactlyInAnyOrder(originalIds.toArray(new String[0])); // expecting matching order
      assertThat(duplicatedDocuments.stream().map(Document::getId).collect(Collectors.toList())).doesNotContain(originalIds.toArray(new String[0]));
   }

   @Test
   public void testDuplicateDocumentsSkipsDocumentsOfAnotherCollection() {
      final var c1 = createCollection("c1");
      final Document own = createDocument(c1, new Document(new DataDocument("a1", "v11")));
      final Document foreign = storeDocument(collection);

      final var duplicatedDocuments = documentFacade.duplicateDocuments(c1.getId(), List.of(own.getId(), foreign.getId()));

      assertThat(duplicatedDocuments).hasSize(1);
      assertThat(duplicatedDocuments.get(0).getCollectionId()).isEqualTo(c1.getId());
      assertThat(documentDao.getDocumentsByCollection(collection.getId())).extracting(Document::getId).containsExactly(foreign.getId());
   }

   @Test
   public void testRunRuleRefusesDocumentOfAnotherCollection() {
      final var c1 = createCollection("c1");
      final var action = new Attribute("a1");
      action.setName("Col1");
      action.setConstraint(new Constraint(ConstraintType.Action, Map.of("rule", "r1")));
      c1.setAttributes(Set.of(action));
      c1.setRules(Map.of("r1", new Rule("r1", Rule.RuleType.BLOCKLY, Rule.RuleTiming.ALL, new DataDocument())));
      collectionDao.updateCollection(c1.getId(), c1, null);
      final Document foreign = storeDocument(collection);

      assertThatThrownBy(() -> documentFacade.runRule(c1.getId(), foreign.getId(), "a1", null))
            .isInstanceOf(ResourceNotFoundException.class);
   }

   // a document the user has no rights to, stored without the facade
   private Document storeDocument(final Collection collection) {
      final Document document = new Document(new DataDocument());
      document.setCollectionId(collection.getId());
      document.setCreatedBy("somebodyElse");
      return documentDao.createDocument(document);
   }

   @Test
   public void testUpdateDocumentData() {
      Collection storedCollection = collectionFacade.getCollection(collection.getId());
      setCollectionUserRoles(storedCollection, Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));

      Document document = createDocument();
      String id = document.getId();

      storedCollection = collectionFacade.getCollection(collection.getId());
      assertThat(storedCollection.getDocumentsCount()).isEqualTo(1);

      DataDocument data = new DataDocument(KEY1, VALUE2);

      ZonedDateTime beforeUpdateTime = ZonedDateTime.now();
      Document updatedDocument = documentFacade.updateDocumentData(collection.getId(), id, data);
      assertThat(updatedDocument).isNotNull();
      assertThat(updatedDocument.getData()).isNotNull();
      assertThat(updatedDocument.getData()).containsEntry(KEY1, VALUE2);

      Document storedDocument = documentDao.getDocumentById(id);
      SoftAssertions assertions = new SoftAssertions();
      assertions.assertThat(storedDocument.getId()).isEqualTo(id);
      assertions.assertThat(storedDocument.getCollectionId()).isEqualTo(collection.getId());
      assertions.assertThat(storedDocument.getCreatedBy()).isEqualTo(this.user.getId());
      assertions.assertThat(storedDocument.getCreationDate()).isBeforeOrEqualTo(beforeUpdateTime);
      assertions.assertThat(storedDocument.getUpdatedBy()).isEqualTo(this.user.getId());
      assertions.assertThat(storedDocument.getUpdateDate()).isAfterOrEqualTo(beforeUpdateTime).isBeforeOrEqualTo(ZonedDateTime.now());
      assertions.assertThat(storedDocument.getDataVersion()).isEqualTo(1);
      assertions.assertThat(storedDocument.getData()).isNull();
      assertions.assertAll();

      DataDocument storedData = dataDao.getData(collection.getId(), id);
      assertThat(storedData).isNotNull();
      assertThat(storedData).containsEntry(KEY1, VALUE2);
      assertThat(storedData).doesNotContainKey(KEY2);

      storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(1);
   }

   @Test
   public void testPatchTaskData() {
      setCollectionGroupRoles(collectionFacade.getCollection(taskCollection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));
      setCollectionUserRoles(collectionFacade.getCollection(taskCollection.getId()), Collections.emptySet());

      Document myDocument = prepareDocument();
      myDocument.getData().append(KEY1, USER);
      myDocument = documentFacade.createDocument(taskCollection.getId(), myDocument);

      Document otherDocument = prepareDocument();
      otherDocument.getData().append(KEY1, "another.user@email.com");
      otherDocument = documentFacade.createDocument(taskCollection.getId(), otherDocument);

      setCollectionGroupRoles(collectionFacade.getCollection(taskCollection.getId()), Collections.emptySet());
      final Document finalOtherDocument = otherDocument;
      assertThatThrownBy(() -> documentFacade.createDocument(taskCollection.getId(), finalOtherDocument))
            .isInstanceOf(NoResourcePermissionException.class);

      DataDocument patchData = new DataDocument(KEY2, "value");
      documentFacade.patchDocumentData(taskCollection.getId(), myDocument.getId(), patchData);
      assertThat(documentFacade.getDocument(taskCollection.getId(), myDocument.getId()).getData().get(KEY2)).isEqualTo("value");

      // Patch data
      assertThatThrownBy(() -> documentFacade.patchDocumentData(taskCollection.getId(), finalOtherDocument.getId(), patchData))
            .isInstanceOf(NoDocumentPermissionException.class);
      assertThatThrownBy(() -> documentFacade.getDocument(taskCollection.getId(), finalOtherDocument.getId()))
            .isInstanceOf(NoDocumentPermissionException.class);

      // Add/Remove favorite
      documentFacade.addFavoriteDocument(taskCollection.getId(), myDocument.getId());
      documentFacade.removeFavoriteDocument(taskCollection.getId(), myDocument.getId());
      assertThatThrownBy(() -> documentFacade.addFavoriteDocument(taskCollection.getId(), finalOtherDocument.getId()))
            .isInstanceOf(NoDocumentPermissionException.class);
      assertThatThrownBy(() -> documentFacade.removeFavoriteDocument(taskCollection.getId(), finalOtherDocument.getId()))
            .isInstanceOf(NoDocumentPermissionException.class);

      // Update data
      final Document finalMyDocument = myDocument;
      documentFacade.updateDocumentData(taskCollection.getId(), myDocument.getId(), patchData);
      assertThatThrownBy(() -> documentFacade.getDocument(taskCollection.getId(), finalMyDocument.getId()))
            .isInstanceOf(NoDocumentPermissionException.class);

      assertThatThrownBy(() -> documentFacade.updateDocumentData(taskCollection.getId(), finalOtherDocument.getId(), patchData))
            .isInstanceOf(NoDocumentPermissionException.class);
   }

   @Test
   public void testPatchDocumentData() {
      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));
      setCollectionUserRoles(collectionFacade.getCollection(collection.getId()), Set.of());

      Document document = createDocument();
      String id = document.getId();

      Collection storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(1);

      DataDocument data = new DataDocument(KEY1, VALUE2);

      ZonedDateTime beforeUpdateTime = ZonedDateTime.now();
      Document updatedDocument = documentFacade.patchDocumentData(collection.getId(), id, data);
      assertThat(updatedDocument).isNotNull();
      assertThat(updatedDocument.getData()).isNotNull();
      assertThat(updatedDocument.getData()).containsEntry(KEY1, VALUE2);

      Document storedDocument = documentDao.getDocumentById(id);
      SoftAssertions assertions = new SoftAssertions();
      assertions.assertThat(storedDocument.getId()).isEqualTo(id);
      assertions.assertThat(storedDocument.getCollectionId()).isEqualTo(collection.getId());
      assertions.assertThat(storedDocument.getCreatedBy()).isEqualTo(this.user.getId());
      assertions.assertThat(storedDocument.getCreationDate()).isBeforeOrEqualTo(beforeUpdateTime);
      assertions.assertThat(storedDocument.getUpdatedBy()).isEqualTo(this.user.getId());
      assertions.assertThat(storedDocument.getUpdateDate()).isAfterOrEqualTo(beforeUpdateTime).isBeforeOrEqualTo(ZonedDateTime.now());
      assertions.assertThat(storedDocument.getDataVersion()).isEqualTo(1);
      assertions.assertThat(storedDocument.getData()).isNull();
      assertions.assertAll();

      DataDocument storedData = dataDao.getData(collection.getId(), id);
      assertThat(storedData).isNotNull();
      assertThat(storedData).containsEntry(KEY1, VALUE2);
      assertThat(storedData).containsEntry(KEY2, VALUE2);

      storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(1);
   }

   @Test
   public void testDeleteDocumentByContributor() {
      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));
      setCollectionUserRoles(collectionFacade.getCollection(collection.getId()), Set.of());

      String id = createDocument().getId();

      Collection storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(1);

      documentFacade.deleteDocument(collection.getId(), id);

      assertThatThrownBy(() -> documentDao.getDocumentById(id))
            .isInstanceOf(ResourceNotFoundException.class);
      assertThat(dataDao.getData(collection.getId(), id)).isEqualTo(new DataDocument());

      storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(0);
   }

   @Test
   public void testDeleteDocument() {
      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));
      setCollectionUserRoles(collectionFacade.getCollection(collection.getId()), Set.of());

      String id = createDocument().getId();

      Collection storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(1);

      documentFacade.deleteDocument(collection.getId(), id);

      assertThatThrownBy(() -> documentDao.getDocumentById(id))
            .isInstanceOf(ResourceNotFoundException.class);
      assertThat(dataDao.getData(collection.getId(), id)).isEqualTo(new DataDocument());

      storedCollection = collectionFacade.getCollection(collection.getId());

      assertThat(storedCollection.getDocumentsCount()).isEqualTo(0);
   }

   @Test
   public void testGetDocument() {
      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));

      String id = createDocument().getId();

      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read)));

      assertThatThrownBy(() -> documentFacade.getDocument(collection.getId(), id))
            .isInstanceOf(NoDocumentPermissionException.class);

      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataRead)));

      Document document = documentFacade.getDocument(collection.getId(), id);
      assertThat(document).isNotNull();

      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read)));

      assertThatThrownBy(() -> documentFacade.getDocument(collection.getId(), id))
            .isInstanceOf(NoDocumentPermissionException.class);

      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));

      document = documentFacade.getDocument(collection.getId(), id);
      assertThat(document).isNotNull();

      SoftAssertions assertions = new SoftAssertions();
      assertions.assertThat(document.getId()).isEqualTo(id);
      assertions.assertThat(document.getCollectionId()).isEqualTo(collection.getId());
      assertions.assertThat(document.getCreatedBy()).isEqualTo(this.user.getId());
      assertions.assertThat(document.getCreationDate()).isBeforeOrEqualTo(ZonedDateTime.now());
      assertions.assertThat(document.getUpdatedBy()).isNull();
      assertions.assertThat(document.getUpdateDate()).isNull();
      assertions.assertAll();

      DataDocument data = document.getData();
      assertThat(data).isNotNull();
      assertThat(data).containsEntry(KEY1, VALUE1);
      assertThat(data).containsEntry(KEY2, VALUE2);
   }

   @Test
   public void testAddFavoriteDocument() {
      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));

      List<String> ids = new LinkedList<>();
      for (int i = 0; i < 10; i++) {
         ids.add(createDocument().getId());
      }

      assertThat(documentFacade.getFavoriteDocumentsIds()).isEmpty();

      documentFacade.addFavoriteDocument(collection.getId(), ids.get(0));
      documentFacade.addFavoriteDocument(collection.getId(), ids.get(3));
      documentFacade.addFavoriteDocument(collection.getId(), ids.get(5));

      assertThat(documentFacade.getFavoriteDocumentsIds()).containsOnly(ids.get(0), ids.get(3), ids.get(5));

      for (int i = 0; i < 10; i++) {
         assertThat(documentFacade.isFavorite(ids.get(i))).isEqualTo(i == 0 || i == 3 || i == 5);
      }
   }

   @Test
   public void testRemoveFavoriteDocument() {
      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute)));

      List<String> ids = new LinkedList<>();
      for (int i = 0; i < 10; i++) {
         ids.add(createDocument().getId());
      }

      documentFacade.addFavoriteDocument(collection.getId(), ids.get(1));
      documentFacade.addFavoriteDocument(collection.getId(), ids.get(2));
      documentFacade.addFavoriteDocument(collection.getId(), ids.get(9));

      assertThat(documentFacade.getFavoriteDocumentsIds()).containsOnly(ids.get(1), ids.get(2), ids.get(9));

      documentFacade.removeFavoriteDocument(collection.getId(), ids.get(1));
      documentFacade.removeFavoriteDocument(collection.getId(), ids.get(9));

      assertThat(documentFacade.getFavoriteDocumentsIds()).containsOnly(ids.get(2));
   }

   @Test
   public void testDocumentComments() {
      setCollectionGroupRoles(collectionFacade.getCollection(collection.getId()), Set.of(new Role(RoleType.Read), new Role(RoleType.DataContribute), new Role(RoleType.CommentContribute)));

      final String firstMessage = "hello this is a cool comment";
      final String secondMessage = "Hello, I fixed this!";
      final Document doc = createDocument();

      final ResourceComment comment1 = new ResourceComment(firstMessage, null);
      comment1.setResourceType(ResourceType.DOCUMENT);
      comment1.setResourceId(doc.getId());

      final ResourceComment comment2 = resourceCommentFacade.createResourceComment(comment1);
      assertThat(comment2.getComment()).isEqualTo(firstMessage);
      assertThat(comment2.getAuthor()).isEqualTo(user.getId());
      assertThat(comment2.getAuthorEmail()).isEqualTo(user.getEmail());
      assertThat(comment2.getAuthorName()).isEqualTo(user.getName());
      assertThat(comment2.getCreationDate().plusSeconds(5).toInstant().getEpochSecond()).isGreaterThan(System.currentTimeMillis() / 1000);
      assertThat(comment2.getUpdateDate()).isNull();

      comment2.setComment(secondMessage);
      final ResourceComment comment3 = resourceCommentFacade.updateResourceComment(comment2);
      assertThat(comment3.getComment()).isEqualTo(secondMessage);
      assertThat(comment3.getUpdateDate().plusSeconds(5).toInstant().getEpochSecond()).isGreaterThan(System.currentTimeMillis() / 1000);

      final List<ResourceComment> comments1 = resourceCommentFacade.getComments(ResourceType.DOCUMENT, doc.getId(), 0, 0);
      assertThat(comments1).hasSize(1);
      assertThat(comments1.get(0)).isEqualTo(comment3);

      Map<String, Integer> counts = resourceCommentFacade.getCommentsCounts(ResourceType.DOCUMENT, Set.of(doc.getId()));
      assertThat(counts).hasSize(1);
      assertThat(counts.get(doc.getId())).isNotNull();
      assertThat(counts.get(doc.getId())).isEqualTo(1);

      resourceCommentFacade.deleteComment(comment3);
      final List<ResourceComment> comments2 = resourceCommentFacade.getComments(ResourceType.DOCUMENT, doc.getId(), 0, 0);
      assertThat(comments2).hasSize(0);

      comment1.setId(null);
      final ResourceComment comment4 = resourceCommentFacade.createResourceComment(comment1);
      assertThat(comment4).isNotEqualTo(comment3);
      resourceCommentFacade.removeDocument(new RemoveDocument(doc));

      final List<ResourceComment> comments3 = resourceCommentFacade.getComments(ResourceType.DOCUMENT, doc.getId(), 0, 0);
      assertThat(comments3).hasSize(0);
   }

   private Collection setCollectionUserRoles(Collection collection, final Set<Role> roles) {
      Permissions permissions = collection.getPermissions();
      permissions.updateUserPermissions(Permission.buildWithRoles(this.user.getId(), roles));
      collection.setPermissions(permissions);
      return collectionDao.updateCollection(collection.getId(), collection, null);
   }

   private Collection setCollectionGroupRoles(Collection collection, final Set<Role> roles) {
      Permissions permissions = collection.getPermissions();
      permissions.updateGroupPermissions(Permission.buildWithRoles(this.group.getId(), roles));
      collection.setPermissions(permissions);
      return collectionDao.updateCollection(collection.getId(), collection, null);
   }
}
