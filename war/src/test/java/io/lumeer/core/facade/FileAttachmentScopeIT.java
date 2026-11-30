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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lumeer.api.model.Collection;
import io.lumeer.api.model.Document;
import io.lumeer.api.model.FileAttachment;
import io.lumeer.api.model.LinkInstance;
import io.lumeer.api.model.LinkType;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.Project;
import io.lumeer.api.model.Role;
import io.lumeer.api.model.RoleType;
import io.lumeer.api.model.User;
import io.lumeer.core.WorkspaceKeeper;
import io.lumeer.core.auth.AuthenticatedUser;
import io.lumeer.core.auth.PermissionsChecker;
import io.lumeer.core.exception.NoDocumentPermissionException;
import io.lumeer.core.exception.NoLinkInstancePermissionException;
import io.lumeer.engine.IntegrationTestBase;
import io.lumeer.engine.api.data.DataDocument;
import io.lumeer.engine.api.exception.InvalidValueException;
import io.lumeer.storage.api.dao.CollectionDao;
import io.lumeer.storage.api.dao.DataDao;
import io.lumeer.storage.api.dao.DocumentDao;
import io.lumeer.storage.api.dao.FileAttachmentDao;
import io.lumeer.storage.api.dao.LinkDataDao;
import io.lumeer.storage.api.dao.LinkInstanceDao;
import io.lumeer.storage.api.dao.LinkTypeDao;
import io.lumeer.storage.api.dao.OrganizationDao;
import io.lumeer.storage.api.dao.ProjectDao;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.exception.ResourceNotFoundException;
import io.lumeer.storage.api.exception.StorageException;

import org.bson.types.ObjectId;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import jakarta.inject.Inject;

/**
 * File attachments are reachable only in their own workspace and only by callers with rights on the parent record.
 */
@ExtendWith(ArquillianExtension.class)
public class FileAttachmentScopeIT extends IntegrationTestBase {

   private static final String USER = AuthenticatedUser.DEFAULT_EMAIL;
   private static final String ATTRIBUTE_ID = "a1";

   private static final Set<Role> NO_ROLES = Collections.emptySet();
   private static final Set<Role> READER = Set.of(new Role(RoleType.Read), new Role(RoleType.DataRead));
   private static final Set<Role> EDITOR = Set.of(new Role(RoleType.Read), new Role(RoleType.DataRead), new Role(RoleType.DataWrite));

   private User user;
   private Organization organization;
   private Project project;
   private Collection collection;
   private Collection otherCollection;
   private Document document;
   private Document otherDocument;
   private LinkType linkType;
   private LinkInstance linkInstance;

   @Inject
   private FileAttachmentFacade fileAttachmentFacade;

   @Inject
   private FileAttachmentDao fileAttachmentDao;

   @Inject
   private OrganizationDao organizationDao;

   @Inject
   private ProjectDao projectDao;

   @Inject
   private UserDao userDao;

   @Inject
   private CollectionDao collectionDao;

   @Inject
   private DocumentDao documentDao;

   @Inject
   private DataDao dataDao;

   @Inject
   private LinkTypeDao linkTypeDao;

   @Inject
   private LinkInstanceDao linkInstanceDao;

   @Inject
   private LinkDataDao linkDataDao;

   @Inject
   private WorkspaceKeeper workspaceKeeper;

   @Inject
   private PermissionsChecker permissionsChecker;

   @BeforeEach
   public void configureWorkspace() {
      user = userDao.createUser(new User(USER));

      final Permission readPermission = Permission.buildWithRoles(user.getId(), Collections.singleton(new Role(RoleType.Read)));

      Organization organization = new Organization();
      organization.setCode("TORG");
      final Permissions organizationPermissions = new Permissions();
      organizationPermissions.updateUserPermissions(readPermission);
      organization.setPermissions(organizationPermissions);
      this.organization = organizationDao.createOrganization(organization);

      user.setOrganizations(Collections.singleton(this.organization.getId()));
      user = userDao.updateUser(user.getId(), user);

      projectDao.setOrganization(this.organization);
      Project project = new Project();
      project.setCode("TPROJ");
      final Permissions projectPermissions = new Permissions();
      projectPermissions.updateUserPermissions(readPermission);
      project.setPermissions(projectPermissions);
      this.project = projectDao.createProject(project);

      workspaceKeeper.setWorkspace(this.organization, this.project);
      collectionDao.setProject(this.project);

      collection = collectionDao.createCollection(new Collection("col1", "col1", "icon", "color", new Permissions()));
      otherCollection = collectionDao.createCollection(new Collection("col2", "col2", "icon", "color", new Permissions()));
      document = createDocument(collection.getId());
      otherDocument = createDocument(otherCollection.getId());

      linkType = linkTypeDao.createLinkType(new LinkType("link", Arrays.asList(collection.getId(), otherCollection.getId()), Collections.emptyList(), null, null, null));
      final LinkInstance link = new LinkInstance(linkType.getId(), Arrays.asList(document.getId(), otherDocument.getId()));
      link.setCreatedBy("someone-else");
      linkInstance = linkInstanceDao.createLinkInstance(link);
      linkDataDao.createData(linkType.getId(), linkInstance.getId(), new DataDocument("k", "v"));

      setRoles(EDITOR);
   }

   // lookup

   @Test
   public void editorGetsOwnAttachment() {
      final FileAttachment stored = store(ownAttachment());

      assertThat(fileAttachmentFacade.getFileAttachment(stored.getId(), false).getId()).isEqualTo(stored.getId());
      assertThat(fileAttachmentFacade.getFileAttachment(stored.getId(), true).getId()).isEqualTo(stored.getId());
   }

   @Test
   public void readerDownloadsButGetsNoUploadLink() {
      final FileAttachment stored = store(ownAttachment());
      setRoles(READER);

      assertThat(fileAttachmentFacade.getFileAttachment(stored.getId(), false).getId()).isEqualTo(stored.getId());
      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(stored.getId(), true))
            .isInstanceOf(NoDocumentPermissionException.class);
   }

   @Test
   public void attachmentOfAnotherProjectIsNotFoundInPublicProject() {
      final FileAttachment foreign = store(attachmentOf(organization.getId(), newId()));
      setRoles(NO_ROLES);
      makeProjectPublic();

      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(foreign.getId(), false))
            .isInstanceOf(ResourceNotFoundException.class);
   }

   @Test
   public void attachmentOfAnotherOrganizationIsNotFound() {
      final FileAttachment foreign = store(attachmentOf(newId(), project.getId()));

      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(foreign.getId(), false))
            .isInstanceOf(ResourceNotFoundException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(foreign.getId(), true))
            .isInstanceOf(ResourceNotFoundException.class);
   }

   @Test
   public void unknownAttachmentIsNotFound() {
      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(newId(), false))
            .isInstanceOf(ResourceNotFoundException.class);
   }

   @Test
   public void callerWithoutRightsIsRefused() {
      final FileAttachment stored = store(ownAttachment());
      setRoles(NO_ROLES);

      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(stored.getId(), false))
            .isInstanceOf(NoDocumentPermissionException.class);
   }

   @Test
   public void publicProjectGrantsNoRightsToSignedInCaller() {
      final FileAttachment stored = store(ownAttachment());
      setRoles(NO_ROLES);
      makeProjectPublic();

      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(stored.getId(), false))
            .isInstanceOf(NoDocumentPermissionException.class);
   }

   @Test
   public void linkAttachmentFollowsTheSameRules() {
      final FileAttachment own = store(linkAttachmentOf(project.getId()));
      final FileAttachment foreign = store(linkAttachmentOf(newId()));

      assertThat(fileAttachmentFacade.getFileAttachment(own.getId(), false).getId()).isEqualTo(own.getId());
      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(foreign.getId(), false))
            .isInstanceOf(ResourceNotFoundException.class);
   }

   // public lookup

   @Test
   public void publicLookupReturnsAttachmentOfThePublicProject() {
      final FileAttachment stored = store(ownAttachment());
      final FileAttachment storedLink = store(linkAttachmentOf(project.getId()));
      setRoles(NO_ROLES);
      makeProjectPublic();

      assertThat(fileAttachmentFacade.getPublicFileAttachment(stored.getId()).getId()).isEqualTo(stored.getId());
      assertThat(fileAttachmentFacade.getPublicFileAttachment(storedLink.getId()).getId()).isEqualTo(storedLink.getId());
   }

   @Test
   public void publicLookupDoesNotReachAnotherProject() {
      final FileAttachment otherProject = store(attachmentOf(organization.getId(), newId()));
      final FileAttachment otherOrganization = store(attachmentOf(newId(), project.getId()));
      makeProjectPublic();

      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(otherProject.getId())).isInstanceOf(ResourceNotFoundException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(otherOrganization.getId())).isInstanceOf(ResourceNotFoundException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(newId())).isInstanceOf(ResourceNotFoundException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment("not-an-id")).isInstanceOf(ResourceNotFoundException.class);
   }

   @Test
   public void publicLookupNeedsPublicProject() {
      final FileAttachment stored = store(ownAttachment());

      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(stored.getId())).isInstanceOf(ResourceNotFoundException.class);
   }

   @Test
   public void publicLookupNeedsExistingParentRecord() {
      final FileAttachment deletedDocument = store(new FileAttachment(organization.getId(), project.getId(), collection.getId(), newId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.DOCUMENT));
      final FileAttachment otherCollectionDocument = store(new FileAttachment(organization.getId(), project.getId(), collection.getId(), otherDocument.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.DOCUMENT));
      final FileAttachment deletedLink = store(new FileAttachment(organization.getId(), project.getId(), linkType.getId(), newId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.LINK));
      makeProjectPublic();

      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(deletedDocument.getId())).isInstanceOf(ResourceNotFoundException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(otherCollectionDocument.getId())).isInstanceOf(ResourceNotFoundException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(deletedLink.getId())).isInstanceOf(ResourceNotFoundException.class);
   }

   // create

   @Test
   public void createStoresAttachmentOfTheWorkspace() {
      final FileAttachment created = fileAttachmentFacade.createFileAttachment(ownAttachment());

      assertThat(fileAttachmentDao.findFileAttachment(created.getId())).isNotNull();
      assertThat(fileAttachmentFacade.createFileAttachments(List.of(ownAttachment()))).hasSize(1);
   }

   @Test
   public void createRejectsAnotherWorkspace() {
      final FileAttachment otherProject = attachmentOf(organization.getId(), newId());
      final FileAttachment otherOrganization = attachmentOf(newId(), project.getId());

      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachment(otherProject)).isInstanceOf(InvalidValueException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachment(otherOrganization)).isInstanceOf(InvalidValueException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachments(List.of(ownAttachment(), otherProject))).isInstanceOf(InvalidValueException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachment(otherProject, new byte[0])).isInstanceOf(InvalidValueException.class);

      assertThat(storedAttachments()).isEmpty();
   }

   @Test
   public void createRejectsDocumentOfAnotherCollection() {
      final FileAttachment mismatched = new FileAttachment(organization.getId(), project.getId(), collection.getId(), otherDocument.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.DOCUMENT);

      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachment(mismatched)).isInstanceOf(InvalidValueException.class);
      assertThat(storedAttachments()).isEmpty();
   }

   @Test
   public void readerCannotCreate() {
      setRoles(READER);

      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachment(ownAttachment())).isInstanceOf(NoDocumentPermissionException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachments(List.of(ownAttachment()))).isInstanceOf(NoDocumentPermissionException.class);
      assertThat(storedAttachments()).isEmpty();
   }

   @Test
   public void bulkCreateChecksEveryParentRecord() {
      final FileAttachment mismatched = new FileAttachment(organization.getId(), project.getId(), collection.getId(), otherDocument.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.DOCUMENT);

      // the first two share a parent record, the third one names a different, wrong one
      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachments(List.of(ownAttachment(), ownAttachment(), mismatched))).isInstanceOf(InvalidValueException.class);
      assertThat(storedAttachments()).isEmpty();

      assertThat(fileAttachmentFacade.createFileAttachments(List.of(ownAttachment(), ownAttachment()))).hasSize(2);
   }

   // link attachments

   @Test
   public void editorCreatesRenamesAndDeletesLinkAttachment() {
      final FileAttachment created = fileAttachmentFacade.createFileAttachment(linkAttachmentOf(project.getId()));

      final FileAttachment body = linkAttachmentOf(project.getId());
      body.setId(created.getId());
      body.setFileName("renamed.txt");
      fileAttachmentFacade.renameFileAttachment(body);
      assertThat(fileAttachmentDao.findFileAttachment(created.getId()).getFileName()).isEqualTo("renamed.txt");

      fileAttachmentFacade.removeFileAttachment(created.getId());
      assertThat(fileAttachmentDao.findFileAttachment(created.getId())).isNull();
   }

   @Test
   public void readerCannotChangeLinkAttachment() {
      final FileAttachment stored = store(linkAttachmentOf(project.getId()));
      final FileAttachment body = linkAttachmentOf(project.getId());
      body.setId(stored.getId());
      body.setFileName("renamed.txt");
      setRoles(READER);

      assertThat(fileAttachmentFacade.getFileAttachment(stored.getId(), false).getId()).isEqualTo(stored.getId());
      assertThatThrownBy(() -> fileAttachmentFacade.getFileAttachment(stored.getId(), true)).isInstanceOf(NoLinkInstancePermissionException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachment(linkAttachmentOf(project.getId()))).isInstanceOf(NoLinkInstancePermissionException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.renameFileAttachment(body)).isInstanceOf(NoLinkInstancePermissionException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.removeFileAttachment(stored.getId())).isInstanceOf(NoLinkInstancePermissionException.class);

      assertThat(fileAttachmentDao.findFileAttachment(stored.getId()).getFileName()).isEqualTo("file.txt");
   }

   @Test
   public void linkAttachmentMustNameTheLinkTypeOfItsLink() {
      final LinkType otherLinkType = linkTypeDao.createLinkType(new LinkType("other link", Arrays.asList(collection.getId(), otherCollection.getId()), Collections.emptyList(), null, null, null));
      final FileAttachment mismatched = new FileAttachment(organization.getId(), project.getId(), otherLinkType.getId(), linkInstance.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.LINK);

      assertThatThrownBy(() -> fileAttachmentFacade.createFileAttachment(mismatched)).isInstanceOf(InvalidValueException.class);

      final FileAttachment stored = store(mismatched);
      makeProjectPublic();
      assertThatThrownBy(() -> fileAttachmentFacade.getPublicFileAttachment(stored.getId())).isInstanceOf(ResourceNotFoundException.class);
   }

   // rename

   @Test
   public void readerCannotRename() {
      final FileAttachment stored = store(ownAttachment());
      final FileAttachment body = ownAttachment();
      body.setId(stored.getId());
      body.setFileName("renamed.txt");
      setRoles(READER);

      assertThatThrownBy(() -> fileAttachmentFacade.renameFileAttachment(body)).isInstanceOf(NoDocumentPermissionException.class);
      assertThat(fileAttachmentDao.findFileAttachment(stored.getId()).getFileName()).isEqualTo("file.txt");
   }

   @Test
   public void renameCannotReachAttachmentOfAnotherProject() {
      final FileAttachment foreign = store(attachmentOf(organization.getId(), newId()));
      final FileAttachment forged = ownAttachment();
      forged.setId(foreign.getId());
      forged.setFileName("renamed.txt");

      assertThatThrownBy(() -> fileAttachmentFacade.renameFileAttachment(forged)).isInstanceOf(ResourceNotFoundException.class);

      final FileAttachment unchanged = fileAttachmentDao.findFileAttachment(foreign.getId());
      assertThat(unchanged.getFileName()).isEqualTo("file.txt");
      assertThat(unchanged.getProjectId()).isEqualTo(foreign.getProjectId());
   }

   @Test
   public void renameChangesOnlyTheFileName() {
      final FileAttachment stored = store(ownAttachment());
      final FileAttachment body = new FileAttachment(newId(), newId(), otherCollection.getId(), otherDocument.getId(), "a2", "renamed.txt", "", FileAttachment.AttachmentType.DOCUMENT);
      body.setId(stored.getId());

      fileAttachmentFacade.renameFileAttachment(body);

      final FileAttachment renamed = fileAttachmentDao.findFileAttachment(stored.getId());
      assertThat(renamed.getFileName()).isEqualTo("renamed.txt");
      assertThat(renamed.getOrganizationId()).isEqualTo(organization.getId());
      assertThat(renamed.getProjectId()).isEqualTo(project.getId());
      assertThat(renamed.getCollectionId()).isEqualTo(collection.getId());
      assertThat(renamed.getDocumentId()).isEqualTo(document.getId());
      assertThat(renamed.getAttributeId()).isEqualTo(ATTRIBUTE_ID);
   }

   @Test
   public void renameRejectsEmptyName() {
      final FileAttachment stored = store(ownAttachment());
      final FileAttachment body = ownAttachment();
      body.setId(stored.getId());
      body.setFileName("");

      assertThatThrownBy(() -> fileAttachmentFacade.renameFileAttachment(body)).isInstanceOf(StorageException.class);
      assertThat(fileAttachmentDao.findFileAttachment(stored.getId()).getFileName()).isEqualTo("file.txt");
   }

   // delete

   @Test
   public void deleteCannotReachAttachmentOfAnotherProject() {
      final FileAttachment own = store(ownAttachment());
      final FileAttachment foreign = store(attachmentOf(organization.getId(), newId()));
      final FileAttachment forged = ownAttachment();
      forged.setId(foreign.getId());

      assertThatThrownBy(() -> fileAttachmentFacade.removeFileAttachment(forged)).isInstanceOf(ResourceNotFoundException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.removeFileAttachment(foreign.getId())).isInstanceOf(ResourceNotFoundException.class);

      assertThat(fileAttachmentDao.findFileAttachment(foreign.getId())).isNotNull();
      assertThat(fileAttachmentDao.findFileAttachment(own.getId())).isNotNull();
   }

   @Test
   public void bulkDeleteSkipsAttachmentsOutsideTheWorkspace() {
      final FileAttachment own = store(ownAttachment());
      final FileAttachment foreign = store(attachmentOf(organization.getId(), newId()));

      // unknown and foreign IDs are skipped alike, as unknown IDs always were
      fileAttachmentFacade.removeFileAttachments(List.of(own.getId(), foreign.getId(), newId()));

      assertThat(fileAttachmentDao.findFileAttachment(foreign.getId())).isNotNull();
      assertThat(fileAttachmentDao.findFileAttachment(own.getId())).isNull();
   }

   @Test
   public void deleteOfUnknownAttachmentIsNotFound() {
      assertThatThrownBy(() -> fileAttachmentFacade.removeFileAttachment(newId())).isInstanceOf(ResourceNotFoundException.class);
   }

   @Test
   public void readerCannotDelete() {
      final FileAttachment stored = store(ownAttachment());
      setRoles(READER);

      assertThatThrownBy(() -> fileAttachmentFacade.removeFileAttachment(stored.getId())).isInstanceOf(NoDocumentPermissionException.class);
      assertThatThrownBy(() -> fileAttachmentFacade.removeFileAttachments(List.of(stored.getId()))).isInstanceOf(NoDocumentPermissionException.class);
      assertThat(fileAttachmentDao.findFileAttachment(stored.getId())).isNotNull();
   }

   @Test
   public void editorDeletesOwnAttachments() {
      final FileAttachment byBody = store(ownAttachment());
      final FileAttachment byId = store(ownAttachment());
      final FileAttachment byIds = store(ownAttachment());

      fileAttachmentFacade.removeFileAttachment(byBody);
      fileAttachmentFacade.removeFileAttachment(byId.getId());
      fileAttachmentFacade.removeFileAttachments(List.of(byIds.getId()));

      assertThat(storedAttachments()).isEmpty();
   }

   private FileAttachment ownAttachment() {
      return attachmentOf(organization.getId(), project.getId());
   }

   // an attachment that names records of the current project, so that only its workspace decides
   private FileAttachment attachmentOf(final String organizationId, final String projectId) {
      return new FileAttachment(organizationId, projectId, collection.getId(), document.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.DOCUMENT);
   }

   private FileAttachment linkAttachmentOf(final String projectId) {
      return new FileAttachment(organization.getId(), projectId, linkType.getId(), linkInstance.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.LINK);
   }

   private FileAttachment store(final FileAttachment fileAttachment) {
      return fileAttachmentDao.createFileAttachment(fileAttachment);
   }

   private List<FileAttachment> storedAttachments() {
      return fileAttachmentDao.findAllFileAttachments(organization, project, collection.getId(), FileAttachment.AttachmentType.DOCUMENT);
   }

   private static String newId() {
      return new ObjectId().toHexString();
   }

   private void setRoles(final Set<Role> roles) {
      for (Collection c : List.of(collection, otherCollection)) {
         final Collection stored = collectionDao.getCollectionById(c.getId());
         final Permissions permissions = new Permissions();
         permissions.updateUserPermissions(new Permission(user.getId(), roles));
         stored.setPermissions(permissions);
         collectionDao.updateCollection(stored.getId(), stored, null);
      }
      permissionsChecker.getPermissionAdapter().invalidateCollectionCache();
      permissionsChecker.getPermissionAdapter().invalidateUserCache();
   }

   private void makeProjectPublic() {
      project.setPublic(true);
      project = projectDao.updateProject(project.getId(), project);
      workspaceKeeper.setProject(project);
   }

   private Document createDocument(final String collectionId) {
      final DataDocument data = new DataDocument("k", "v");
      final Document document = new Document(data);
      document.setCollectionId(collectionId);
      document.setCreatedBy("someone-else");
      document.setCreationDate(ZonedDateTime.now());
      final Document stored = documentDao.createDocument(document);
      stored.setData(dataDao.createData(collectionId, stored.getId(), data));
      return stored;
   }
}
