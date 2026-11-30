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
package io.lumeer.storage.mongodb;

import static org.assertj.core.api.Assertions.assertThat;

import io.lumeer.storage.api.StorageCleaner.Orphan;
import io.lumeer.storage.api.StorageCleaner.OrphanKind;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

public class MongoStorageCleanerTest extends MongoDbTestBase {

   private MongoStorageCleaner cleaner;

   private String organization;
   private String project;
   private String table;
   private String linkType;

   @BeforeEach
   public void createStoredWorkspace() {
      cleaner = new MongoStorageCleaner(mongoDbStorage, mongoDbStorage);

      organization = oldId();
      project = oldId();
      table = oldId();
      linkType = oldId();

      store("organizations", organization);
      store("projects_o-" + organization, project);
      store("collections_p-" + project, table);
      store("linktypes_p-" + project, linkType);
      create("groups_o-" + organization, "payments_o-" + organization, "fav_view-" + organization,
            "documents_p-" + project, "views_p-" + project, "comments_p-" + project, "dashboard-data_p-" + project,
            "data_c-" + table, "linkData_c-" + linkType);
   }

   @Test
   public void storedWorkspaceHasNoOrphans() {
      assertThat(cleaner.findOrphans()).isEmpty();
   }

   @Test
   public void findsStorageOfDeletedOrganization() {
      final String deleted = oldId();
      create("projects_o-" + deleted, "groups_o-" + deleted, "fav_collection-" + deleted, "informationStore_o-" + deleted);

      assertThat(names(OrphanKind.ORGANIZATION)).containsExactlyInAnyOrder(
            "projects_o-" + deleted, "groups_o-" + deleted, "fav_collection-" + deleted, "informationStore_o-" + deleted);
      assertThat(cleaner.findOrphans()).hasSize(4);
   }

   @Test
   public void findsStorageOfDeletedProject() {
      final String deleted = oldId();
      create("collections_p-" + deleted, "documents_p-" + deleted, "linkinstances_p-" + deleted, "auditlog_p-" + deleted,
            "functions_p-" + deleted, "default_configs_p-" + deleted, "sequences_p-" + deleted);

      assertThat(names(OrphanKind.PROJECT)).hasSize(7).allMatch(name -> name.endsWith(deleted));
      assertThat(cleaner.findOrphans()).hasSize(7);
   }

   @Test
   public void findsProjectsOfDeletedOrganization() {
      final String deletedOrganization = oldId();
      final String itsProject = oldId();
      final String itsTable = oldId();
      store("projects_o-" + deletedOrganization, itsProject);
      store("collections_p-" + itsProject, itsTable);
      create("data_c-" + itsTable);

      assertThat(names(OrphanKind.ORGANIZATION)).containsExactly("projects_o-" + deletedOrganization);
      assertThat(names(OrphanKind.PROJECT)).containsExactly("collections_p-" + itsProject);
      assertThat(names(OrphanKind.TABLE_DATA)).containsExactly("data_c-" + itsTable);
   }

   @Test
   public void findsRecordsOfDeletedTableAndLinkType() {
      final String deletedTable = oldId();
      final String deletedLinkType = oldId();
      create("data_c-" + deletedTable, "linkData_c-" + deletedLinkType);

      assertThat(names(OrphanKind.TABLE_DATA)).containsExactly("data_c-" + deletedTable);
      assertThat(names(OrphanKind.LINK_DATA)).containsExactly("linkData_c-" + deletedLinkType);
      assertThat(cleaner.findOrphans()).hasSize(2);
   }

   @Test
   public void leavesRecentStorageAlone() {
      final String recent = new ObjectId().toHexString();
      create("data_c-" + recent, "linkData_c-" + recent, "documents_p-" + recent, "projects_o-" + recent);

      assertThat(cleaner.findOrphans()).isEmpty();
   }

   @Test
   public void leavesUnknownStorageAlone() {
      final String deleted = oldId();
      create("users", "userLogins", "delayed_actions", "something_p-" + deleted, "data_c-notAnId", "data_c-", "backup_data_c-" + deleted);

      assertThat(cleaner.findOrphans()).isEmpty();
   }

   @Test
   public void findsNothingWithoutAnyOrganization() {
      database.getCollection("organizations").drop();

      assertThat(cleaner.findOrphans()).isEmpty();
   }

   @Test
   public void findsAndRemovesRecordsOfDeletedOrganization() {
      final String deleted = oldId();
      final String recent = new ObjectId().toHexString();
      for (final String owner : List.of(deleted, deleted, organization, recent)) {
         database.getCollection("userNotifications").insertOne(new Document("data", new Document("organizationId", owner)));
      }
      database.getCollection("userNotifications").insertOne(new Document("data", new Document("other", "value")));
      database.getCollection("delayed_actions").insertOne(new Document("data", new Document("organizationId", deleted)));
      database.getCollection("delayed_actions").insertOne(new Document("data", new Document("organizationId", organization)));

      final List<Orphan> orphans = cleaner.findOrphans();
      assertThat(orphans).containsExactlyInAnyOrder(
            new Orphan(OrphanKind.NOTIFICATIONS, "userNotifications", deleted, 2),
            new Orphan(OrphanKind.SCHEDULED_ACTIONS, "delayed_actions", deleted, 1));

      orphans.forEach(cleaner::drop);

      assertThat(cleaner.findOrphans()).isEmpty();
      assertThat(database.getCollection("userNotifications").countDocuments()).isEqualTo(3);
      assertThat(database.getCollection("delayed_actions").countDocuments()).isEqualTo(1);
   }

   @Test
   public void findsAndRemovesFilesOfDeletedProjectsAndOrganizations() {
      final String deletedOrganization = oldId();
      final String itsProject = oldId();
      final String deletedProject = oldId();
      final String recentProject = new ObjectId().toHexString();
      attachment(organization, project);
      attachment(organization, deletedProject);
      attachment(organization, deletedProject);
      attachment(organization, recentProject);
      attachment(deletedOrganization, itsProject);
      attachment(deletedOrganization, "notAnId");

      final List<Orphan> orphans = cleaner.findOrphans();
      assertThat(orphans).containsExactlyInAnyOrder(
            new Orphan(OrphanKind.FILE_ATTACHMENTS, "fileAttachments", organization + "/" + deletedProject, 2),
            new Orphan(OrphanKind.FILE_ATTACHMENTS, "fileAttachments", deletedOrganization + "/" + itsProject, 1));

      orphans.forEach(cleaner::drop);

      assertThat(cleaner.findOrphans()).isEmpty();
      assertThat(database.getCollection("fileAttachments").countDocuments()).isEqualTo(3);
   }

   @Test
   public void leavesFilesOfOrganizationWithProjectsElsewhereAlone() {
      final String elsewhere = oldId();
      store("organizations", elsewhere);
      attachment(elsewhere, oldId());

      assertThat(cleaner.findOrphans()).isEmpty();
   }

   @Test
   public void ignoresOwnersThatAreNotText() {
      database.getCollection("userNotifications").insertOne(new Document("data", new Document("organizationId", 42)));
      database.getCollection("userNotifications").insertOne(new Document("data", new Document("organizationId", null)));
      database.getCollection("fileAttachments").insertOne(new Document("organizationId", 42).append("projectId", null));

      assertThat(cleaner.findOrphans()).isEmpty();
   }

   @Test
   public void dropsOnlyTheOrphan() {
      final String deletedTable = oldId();
      create("data_c-" + deletedTable);

      final List<Orphan> orphans = cleaner.findOrphans();
      assertThat(orphans).hasSize(1);
      cleaner.drop(orphans.get(0));

      assertThat(cleaner.findOrphans()).isEmpty();
      assertThat(mongoDbStorage.getAllCollections()).contains("data_c-" + table, "linkData_c-" + linkType, "documents_p-" + project)
                                                    .doesNotContain("data_c-" + deletedTable);
   }

   private List<String> names(final OrphanKind kind) {
      return cleaner.findOrphans().stream().filter(orphan -> orphan.kind() == kind).map(Orphan::name).collect(Collectors.toList());
   }

   private String oldId() {
      return new ObjectId(Date.from(Instant.now().minus(30, ChronoUnit.DAYS))).toHexString();
   }

   private void attachment(final String organizationId, final String projectId) {
      database.getCollection("fileAttachments").insertOne(new Document("organizationId", organizationId).append("projectId", projectId).append("fileName", "file.txt"));
   }

   private void store(final String collectionName, final String id) {
      database.getCollection(collectionName).insertOne(new Document("_id", new ObjectId(id)));
   }

   private void create(final String... collectionNames) {
      for (final String collectionName : collectionNames) {
         database.createCollection(collectionName);
      }
   }
}
