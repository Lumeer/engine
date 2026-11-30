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

import io.lumeer.api.model.Collection;
import io.lumeer.api.model.CollectionPurpose;
import io.lumeer.api.model.CollectionPurposeType;
import io.lumeer.api.model.Document;
import io.lumeer.api.model.FileAttachment;
import io.lumeer.api.model.LinkInstance;
import io.lumeer.api.model.LinkType;
import io.lumeer.api.model.Organization;
import io.lumeer.api.model.Permission;
import io.lumeer.api.model.Permissions;
import io.lumeer.api.model.Perspective;
import io.lumeer.api.model.Project;
import io.lumeer.api.model.Query;
import io.lumeer.api.model.User;
import io.lumeer.api.model.View;
import io.lumeer.core.auth.AuthenticatedUser;
import io.lumeer.engine.api.data.DataDocument;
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
import io.lumeer.storage.api.dao.ViewDao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bson.types.ObjectId;
import org.jboss.arquillian.junit5.ArquillianExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Collections;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * The routes of public projects are served without any login. They give the whole content of a project that is public
 * and nothing of any other project, whatever rights the default user or anybody else has there.
 */
@ExtendWith(ArquillianExtension.class)
public class PublicServiceIT extends ServiceIntegrationTestBase {

   private static final String ATTRIBUTE_ID = "a1";

   private final ObjectMapper mapper = new ObjectMapper();

   private Organization organization;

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
   private ViewDao viewDao;

   @Inject
   private FileAttachmentDao fileAttachmentDao;

   /**
    * Content of one project: a collection of tasks with two records, another collection with one record,
    * a link between them, a view and file attachments.
    */
   private static class Content {
      Project project;
      Collection tasks;
      Collection other;
      Document task;
      Document otherDocument;
      LinkType linkType;
      LinkInstance linkInstance;
      FileAttachment attachment;
      FileAttachment linkAttachment;
   }

   @BeforeEach
   public void configureOrganization() {
      Organization organization = new Organization();
      organization.setCode("TORG");
      organization.setPermissions(new Permissions());
      this.organization = organizationDao.createOrganization(organization);
      projectDao.setOrganization(this.organization);
   }

   // a project that is not public

   @Test
   public void privateProjectGivesNoTasks() throws Exception {
      final Content content = createContent("TPRIV", false, defaultUserWithAllRights());

      final JsonNode tasks = get(content, "tasks");

      assertThat(tasks.get("documents")).isEmpty();
      assertThat(tasks.get("linkInstances")).isEmpty();
   }

   @Test
   public void privateProjectGivesNoRecords() throws Exception {
      final Content content = createContent("TPRIV", false, defaultUserWithAllRights());

      assertThat(get(content, "documents")).isEmpty();
      assertThat(get(content, "link-instances")).isEmpty();

      final JsonNode documentsAndLinks = get(content, "documentsAndLinks");
      assertThat(documentsAndLinks.get("documents")).isEmpty();
      assertThat(documentsAndLinks.get("linkInstances")).isEmpty();
   }

   @Test
   public void privateProjectGivesNoStructure() throws Exception {
      final Content content = createContent("TPRIV", false, defaultUserWithAllRights());

      assertThat(request(content, "").getStatus()).isGreaterThanOrEqualTo(400);
      assertThat(get(content, "collections")).isEmpty();
      assertThat(get(content, "views")).isEmpty();
      assertThat(get(content, "link-types")).isEmpty();
   }

   @Test
   public void privateProjectGivesNoAttachments() throws Exception {
      final Content content = createContent("TPRIV", false, defaultUserWithAllRights());

      assertThat(get(content, "files/collection/" + content.tasks.getId())).isEmpty();
      assertThat(get(content, "files/link/" + content.linkType.getId())).isEmpty();
      assertThat(request(content, "files/" + content.attachment.getId()).getStatusInfo()).isEqualTo(Response.Status.NOT_FOUND);
   }

   // a public project

   @Test
   public void publicProjectGivesItsContentWithoutAnyUser() throws Exception {
      final Content content = createContent("TPUB", true, null);

      assertThat(get(content, "").get("id").asText()).isEqualTo(content.project.getId());
      assertThat(get(content, "collections")).hasSize(2);
      assertThat(get(content, "views")).hasSize(1);
      assertThat(get(content, "link-types")).hasSize(1);
      assertThat(get(content, "link-instances")).hasSize(1);
      assertThat(get(content, "documents")).hasSize(3);

      final JsonNode documentsAndLinks = get(content, "documentsAndLinks");
      assertThat(documentsAndLinks.get("documents")).hasSize(3);
      assertThat(documentsAndLinks.get("linkInstances")).hasSize(1);

      assertThat(userDao.getUserById(AuthenticatedUser.GUEST_USER_ID)).isNull();
   }

   /**
    * The request is served as the guest even where the default user has all the rights: the project comes with the read right
    * of the guest only, the roles of the default user are not in the answer.
    */
   @Test
   public void publicProjectIsServedAsGuest() throws Exception {
      final User defaultUser = defaultUserWithAllRights();
      final Content content = createContent("TPUB", true, defaultUser);

      final JsonNode users = get(content, "").get("permissions").get("users");

      assertThat(users).hasSize(1);
      assertThat(users.get(0).get("id").asText()).isEqualTo(AuthenticatedUser.GUEST_USER_ID);
      assertThat(users.findValuesAsText("id")).doesNotContain(defaultUser.getId());
      assertThat(users.get(0).get("roles")).hasSize(1);
      assertThat(userDao.getUserById(AuthenticatedUser.GUEST_USER_ID)).isNull();
   }

   @Test
   public void publicProjectGivesItsTasks() throws Exception {
      final Content content = createContent("TPUB", true, null);

      final JsonNode tasks = get(content, "tasks");

      assertThat(tasks.get("documents")).hasSize(2);
      assertThat(tasks.get("documents").findValuesAsText("collectionId")).containsOnly(content.tasks.getId());
   }

   @Test
   public void publicProjectGivesAttachmentsOfExistingRecords() throws Exception {
      final Content content = createContent("TPUB", true, null);
      // an attachment whose record does not exist any more
      fileAttachmentDao.createFileAttachment(new FileAttachment(organization.getId(), content.project.getId(), content.tasks.getId(), new ObjectId().toHexString(), ATTRIBUTE_ID, "lost.txt", "", FileAttachment.AttachmentType.DOCUMENT));
      fileAttachmentDao.createFileAttachment(new FileAttachment(organization.getId(), content.project.getId(), content.linkType.getId(), new ObjectId().toHexString(), ATTRIBUTE_ID, "lost.txt", "", FileAttachment.AttachmentType.LINK));
      // attachments that name a record of another collection, resp. a record that is not a link
      fileAttachmentDao.createFileAttachment(new FileAttachment(organization.getId(), content.project.getId(), content.tasks.getId(), content.otherDocument.getId(), ATTRIBUTE_ID, "elsewhere.txt", "", FileAttachment.AttachmentType.DOCUMENT));
      fileAttachmentDao.createFileAttachment(new FileAttachment(organization.getId(), content.project.getId(), content.linkType.getId(), content.task.getId(), ATTRIBUTE_ID, "elsewhere.txt", "", FileAttachment.AttachmentType.LINK));

      final JsonNode attachments = get(content, "files/collection/" + content.tasks.getId());
      final JsonNode linkAttachments = get(content, "files/link/" + content.linkType.getId());

      assertThat(attachments.findValuesAsText("id")).containsExactly(content.attachment.getId());
      assertThat(linkAttachments.findValuesAsText("id")).containsExactly(content.linkAttachment.getId());
      assertThat(get(content, "files/" + content.attachment.getId()).get("id").asText()).isEqualTo(content.attachment.getId());
      assertThat(get(content, "files/collection/" + new ObjectId().toHexString())).isEmpty();
      assertThat(get(content, "files/link/" + new ObjectId().toHexString())).isEmpty();
   }

   @Test
   public void publicProjectDoesNotDependOnTheCaller() throws Exception {
      final Content content = createContent("TPUB", true, defaultUserWithAllRights());

      final Response response = client.target(publicPath(content) + "documents")
                                      .request(MediaType.APPLICATION_JSON)
                                      .header("Test-User", "somebody@lumeer.io")
                                      .buildGet().invoke();

      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      assertThat(mapper.readTree(response.readEntity(String.class))).hasSize(3);
      assertThat(userDao.getUserByEmail("somebody@lumeer.io")).isNull();
   }

   @Test
   public void unknownProjectGivesNothing() throws Exception {
      final Content content = createContent("TPUB", true, null);
      final String unknownProject = basePath() + "p/organizations/" + organization.getId() + "/projects/" + new ObjectId().toHexString() + "/";

      for (final String path : new String[] { "documents", "tasks", "collections" }) {
         final Response response = client.target(unknownProject + path).request(MediaType.APPLICATION_JSON).buildGet().invoke();
         final String body = response.readEntity(String.class);

         assertThat(body).doesNotContain(content.task.getId());
         assertThat(body).doesNotContain(content.tasks.getId());
      }
   }

   private User defaultUserWithAllRights() {
      final User existing = userDao.getUserByEmail(AuthenticatedUser.DEFAULT_EMAIL);
      final User user = existing != null ? existing : userDao.createUser(new User(AuthenticatedUser.DEFAULT_EMAIL));

      organization.getPermissions().updateUserPermissions(Permission.buildWithRoles(user.getId(), Organization.ROLES));
      organization = organizationDao.updateOrganization(organization.getId(), organization);

      user.setOrganizations(Collections.singleton(organization.getId()));
      return userDao.updateUser(user.getId(), user);
   }

   private Content createContent(final String code, final boolean isPublic, final User owner) {
      final Content content = new Content();

      Project project = new Project();
      project.setCode(code);
      project.setPublic(isPublic);
      project.setPermissions(permissions(owner, Project.ROLES));
      content.project = projectDao.createProject(project);

      collectionDao.setProject(content.project);
      documentDao.setProject(content.project);
      linkTypeDao.setProject(content.project);
      linkInstanceDao.setProject(content.project);
      viewDao.setProject(content.project);

      final Collection tasks = new Collection("tasks", "tasks", "icon", "color", permissions(owner, Collection.ROLES));
      tasks.setPurpose(new CollectionPurpose(CollectionPurposeType.Tasks, new DataDocument()));
      content.tasks = collectionDao.createCollection(tasks);
      content.other = collectionDao.createCollection(new Collection("other", "other", "icon", "color", permissions(owner, Collection.ROLES)));

      content.task = createDocument(content.tasks.getId());
      createDocument(content.tasks.getId());
      content.otherDocument = createDocument(content.other.getId());
      final Document otherDocument = content.otherDocument;

      content.linkType = linkTypeDao.createLinkType(new LinkType("link", Arrays.asList(content.tasks.getId(), content.other.getId()), Collections.emptyList(), null, null, null));
      final LinkInstance linkInstance = new LinkInstance(content.linkType.getId(), Arrays.asList(content.task.getId(), otherDocument.getId()));
      linkInstance.setCreatedBy("someone-else");
      content.linkInstance = linkInstanceDao.createLinkInstance(linkInstance);
      linkDataDao.createData(content.linkType.getId(), content.linkInstance.getId(), new DataDocument("k", "v"));

      viewDao.createView(new View("view", "view", "icon", "color", null, null, permissions(owner, View.ROLES), new Query(), Collections.emptyList(), Perspective.Table, null, null, "someone-else", Collections.emptyList()));

      content.attachment = fileAttachmentDao.createFileAttachment(new FileAttachment(organization.getId(), content.project.getId(), content.tasks.getId(), content.task.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.DOCUMENT));
      content.linkAttachment = fileAttachmentDao.createFileAttachment(new FileAttachment(organization.getId(), content.project.getId(), content.linkType.getId(), content.linkInstance.getId(), ATTRIBUTE_ID, "file.txt", "", FileAttachment.AttachmentType.LINK));

      return content;
   }

   private static Permissions permissions(final User owner, final java.util.Set<io.lumeer.api.model.Role> roles) {
      final Permissions permissions = new Permissions();
      if (owner != null) {
         permissions.updateUserPermissions(Permission.buildWithRoles(owner.getId(), roles));
      }
      return permissions;
   }

   private Document createDocument(final String collectionId) {
      final DataDocument data = new DataDocument("k", "v");
      final Document document = new Document(data);
      document.setCollectionId(collectionId);
      document.setCreatedBy("someone-else");
      document.setCreationDate(ZonedDateTime.now());
      final Document stored = documentDao.createDocument(document);
      dataDao.createData(collectionId, stored.getId(), data);
      return stored;
   }

   private String publicPath(final Content content) {
      return basePath() + "p/organizations/" + organization.getId() + "/projects/" + content.project.getId() + "/";
   }

   private Response request(final Content content, final String path) {
      return client.target(publicPath(content) + path).request(MediaType.APPLICATION_JSON).buildGet().invoke();
   }

   private JsonNode get(final Content content, final String path) throws Exception {
      final Response response = request(content, path);
      assertThat(response.getStatusInfo()).isEqualTo(Response.Status.OK);
      return mapper.readTree(response.readEntity(String.class));
   }
}
