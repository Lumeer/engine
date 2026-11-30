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

import io.lumeer.engine.api.data.DataStorage;
import io.lumeer.storage.api.StorageCleaner;
import io.lumeer.storage.mongodb.dao.collection.MongoDataDao;
import io.lumeer.storage.mongodb.dao.collection.MongoLinkDataDao;
import io.lumeer.storage.mongodb.dao.organization.MongoFavoriteItemDao;
import io.lumeer.storage.mongodb.dao.organization.MongoInformationStoreDao;
import io.lumeer.storage.mongodb.dao.organization.MongoInitialUserDataDao;
import io.lumeer.storage.mongodb.dao.organization.MongoPaymentDao;
import io.lumeer.storage.mongodb.dao.organization.MongoProjectDao;
import io.lumeer.storage.mongodb.dao.organization.MongoResourceVariableDao;
import io.lumeer.storage.mongodb.dao.organization.MongoSelectionListDao;
import io.lumeer.storage.mongodb.dao.project.MongoAuditRecordDao;
import io.lumeer.storage.mongodb.dao.project.MongoCollectionDao;
import io.lumeer.storage.mongodb.dao.project.MongoDashboardDataDao;
import io.lumeer.storage.mongodb.dao.project.MongoDefaultViewConfigDao;
import io.lumeer.storage.mongodb.dao.project.MongoDocumentDao;
import io.lumeer.storage.mongodb.dao.project.MongoFunctionDao;
import io.lumeer.storage.mongodb.dao.project.MongoLinkInstanceDao;
import io.lumeer.storage.mongodb.dao.project.MongoLinkTypeDao;
import io.lumeer.storage.mongodb.dao.project.MongoResourceCommentDao;
import io.lumeer.storage.mongodb.dao.project.MongoSequenceDao;
import io.lumeer.storage.mongodb.dao.project.MongoViewDao;
import io.lumeer.api.model.DelayedAction;
import io.lumeer.api.model.UserNotification;
import io.lumeer.storage.mongodb.codecs.FileAttachmentCodec;
import io.lumeer.storage.mongodb.dao.system.MongoDelayedActionDao;
import io.lumeer.storage.mongodb.dao.system.MongoFileAttachmentDao;
import io.lumeer.storage.mongodb.dao.system.MongoGroupDao;
import io.lumeer.storage.mongodb.dao.system.MongoOrganizationDao;
import io.lumeer.storage.mongodb.dao.system.MongoUserNotificationDao;

import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import org.bson.BsonValue;
import org.bson.Document;
import org.bson.types.ObjectId;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the collections of deleted organizations, projects, tables and link types by their names,
 * the owner of a collection is the id at the end of its name. In the collections shared by all
 * organizations it finds the records of deleted organizations and projects.
 */
public class MongoStorageCleaner implements StorageCleaner {

   /**
    * Collections whose owner was created within this period are left alone. The owner might be just
    * being created and not stored yet.
    */
   static final Duration MIN_AGE = Duration.ofDays(1);

   private static final String ID = "_id";

   static final List<String> ORGANIZATION_PREFIXES = List.of(
         MongoProjectDao.PREFIX,
         MongoGroupDao.PREFIX,
         MongoPaymentDao.PREFIX,
         MongoSelectionListDao.PREFIX,
         MongoResourceVariableDao.PREFIX,
         MongoInitialUserDataDao.PREFIX,
         MongoInformationStoreDao.PREFIX,
         MongoFavoriteItemDao.PREFIX_COLLECTIONS,
         MongoFavoriteItemDao.PREFIX_DOCUMENTS,
         MongoFavoriteItemDao.PREFIX_VIEWS
   );

   static final List<String> PROJECT_PREFIXES = List.of(
         MongoCollectionDao.PREFIX,
         MongoDocumentDao.PREFIX,
         MongoViewDao.PREFIX,
         MongoLinkTypeDao.PREFIX,
         MongoLinkInstanceDao.PREFIX,
         MongoSequenceDao.PREFIX,
         MongoAuditRecordDao.PREFIX,
         MongoResourceCommentDao.PREFIX,
         MongoFunctionDao.PREFIX,
         MongoDashboardDataDao.PREFIX,
         MongoDefaultViewConfigDao.PREFIX
   );

   /** shared collections of the system database and their field with the id of the organization */
   static final Map<OrphanKind, String[]> ORGANIZATION_RECORDS = Map.of(
         OrphanKind.NOTIFICATIONS, new String[] { MongoUserNotificationDao.COLLECTION_NAME, UserNotification.DATA + "." + UserNotification.OrganizationShared.ORGANIZATION_ID },
         OrphanKind.SCHEDULED_ACTIONS, new String[] { MongoDelayedActionDao.COLLECTION_NAME, DelayedAction.DATA + "." + DelayedAction.DATA_ORGANIZATION_ID }
   );

   private final MongoDatabase systemDatabase;
   private final MongoDatabase userDatabase;

   public MongoStorageCleaner(final DataStorage systemDataStorage, final DataStorage userDataStorage) {
      this.systemDatabase = (MongoDatabase) systemDataStorage.getDatabase();
      this.userDatabase = (MongoDatabase) userDataStorage.getDatabase();
   }

   @Override
   public List<Orphan> findOrphans() {
      // the names are read before the owners, so that everything created in between has its owner stored
      final Set<String> names = userDatabase.listCollectionNames().into(new HashSet<>());
      final Instant newestOwner = Instant.now().minus(MIN_AGE);

      final Set<String> organizationIds = readIds(systemDatabase, MongoOrganizationDao.COLLECTION_NAME);
      if (organizationIds.isEmpty()) {
         // without any organization everything would look orphaned, which is rather a wrong database than the truth
         return List.of();
      }
      final Set<String> projectIds = new HashSet<>();
      // organizations whose list of projects is in this database, others may keep their projects in a database of their own
      final Set<String> organizationsHere = new HashSet<>();
      organizationIds.forEach(organizationId -> {
         if (names.contains(MongoProjectDao.PREFIX + organizationId)) {
            organizationsHere.add(organizationId);
            projectIds.addAll(readIds(userDatabase, MongoProjectDao.PREFIX + organizationId));
         }
      });
      final Set<String> collectionIds = new HashSet<>();
      final Set<String> linkTypeIds = new HashSet<>();
      projectIds.forEach(projectId -> {
         collectionIds.addAll(readIds(names, MongoCollectionDao.PREFIX + projectId));
         linkTypeIds.addAll(readIds(names, MongoLinkTypeDao.PREFIX + projectId));
      });

      final List<Orphan> orphans = new ArrayList<>();
      names.stream().sorted().forEach(name -> {
         final Orphan orphan = orphanOrNull(name, organizationIds, projectIds, collectionIds, linkTypeIds, newestOwner);
         if (orphan != null) {
            orphans.add(orphan);
         }
      });
      for (final OrphanKind kind : List.of(OrphanKind.NOTIFICATIONS, OrphanKind.SCHEDULED_ACTIONS)) {
         final String collectionName = ORGANIZATION_RECORDS.get(kind)[0];
         final String field = ORGANIZATION_RECORDS.get(kind)[1];
         final List<String> owners = new ArrayList<>();
         for (final BsonValue owner : systemDatabase.getCollection(collectionName).distinct(field, BsonValue.class)) {
            if (owner != null && owner.isString()) {
               owners.add(owner.asString().getValue());
            }
         }
         owners.stream().filter(ownerId -> isOrphaned(ownerId, organizationIds, newestOwner)).sorted().forEach(ownerId -> {
            final long count = systemDatabase.getCollection(collectionName).countDocuments(Filters.eq(field, ownerId));
            if (count > 0) {
               orphans.add(new Orphan(kind, collectionName, ownerId, count));
            }
         });
      }
      orphans.addAll(findOrphanedFileAttachments(organizationIds, organizationsHere, projectIds, newestOwner));
      return orphans;
   }

   private List<Orphan> findOrphanedFileAttachments(final Set<String> organizationIds, final Set<String> organizationsHere,
         final Set<String> projectIds, final Instant newestOwner) {
      final List<Orphan> orphans = new ArrayList<>();
      final Document workspace = new Document(FileAttachmentCodec.ORGANIZATION_ID, "$" + FileAttachmentCodec.ORGANIZATION_ID)
            .append(FileAttachmentCodec.PROJECT_ID, "$" + FileAttachmentCodec.PROJECT_ID);
      for (final Document group : systemDatabase.getCollection(MongoFileAttachmentDao.COLLECTION_NAME)
                                                .aggregate(List.of(Aggregates.group(workspace, Accumulators.sum("count", 1))))) {
         final Document id = group.get(ID, Document.class);
         final Object organizationId = id.get(FileAttachmentCodec.ORGANIZATION_ID);
         final Object projectId = id.get(FileAttachmentCodec.PROJECT_ID);
         // the project has to be a valid id in any case, the location of the files is made of it
         if (organizationId instanceof String organization && projectId instanceof String project && ObjectId.isValid(organization) && ObjectId.isValid(project)
               && (isOrphaned(organization, organizationIds, newestOwner) || (organizationsHere.contains(organization) && isOrphaned(project, projectIds, newestOwner)))) {
            orphans.add(new Orphan(OrphanKind.FILE_ATTACHMENTS, MongoFileAttachmentDao.COLLECTION_NAME, organization + "/" + project, ((Number) group.get("count")).longValue()));
         }
      }
      orphans.sort(java.util.Comparator.comparing(Orphan::ownerId));
      return orphans;
   }

   @Override
   public void drop(final Orphan orphan) {
      if (orphan.kind().isStorage()) {
         userDatabase.getCollection(orphan.name()).drop();
      } else if (orphan.kind() == OrphanKind.FILE_ATTACHMENTS) {
         final String[] workspace = orphan.ownerId().split("/");
         systemDatabase.getCollection(MongoFileAttachmentDao.COLLECTION_NAME).deleteMany(Filters.and(
               Filters.eq(FileAttachmentCodec.ORGANIZATION_ID, workspace[0]),
               Filters.eq(FileAttachmentCodec.PROJECT_ID, workspace[1])));
      } else {
         final String[] records = ORGANIZATION_RECORDS.get(orphan.kind());
         systemDatabase.getCollection(records[0]).deleteMany(Filters.eq(records[1], orphan.ownerId()));
      }
   }

   private Orphan orphanOrNull(final String name, final Set<String> organizationIds, final Set<String> projectIds,
         final Set<String> collectionIds, final Set<String> linkTypeIds, final Instant newestOwner) {
      if (name.startsWith(MongoDataDao.PREFIX)) {
         return orphanOrNull(name, MongoDataDao.PREFIX, OrphanKind.TABLE_DATA, collectionIds, newestOwner);
      }
      if (name.startsWith(MongoLinkDataDao.PREFIX)) {
         return orphanOrNull(name, MongoLinkDataDao.PREFIX, OrphanKind.LINK_DATA, linkTypeIds, newestOwner);
      }
      for (final String prefix : PROJECT_PREFIXES) {
         if (name.startsWith(prefix)) {
            return orphanOrNull(name, prefix, OrphanKind.PROJECT, projectIds, newestOwner);
         }
      }
      for (final String prefix : ORGANIZATION_PREFIXES) {
         if (name.startsWith(prefix)) {
            return orphanOrNull(name, prefix, OrphanKind.ORGANIZATION, organizationIds, newestOwner);
         }
      }
      return null;
   }

   private Orphan orphanOrNull(final String name, final String prefix, final OrphanKind kind, final Set<String> storedIds, final Instant newestOwner) {
      final String ownerId = name.substring(prefix.length());
      return isOrphaned(ownerId, storedIds, newestOwner) ? new Orphan(kind, name, ownerId, 1) : null;
   }

   private boolean isOrphaned(final String ownerId, final Set<String> storedIds, final Instant newestOwner) {
      if (!ObjectId.isValid(ownerId) || storedIds.contains(ownerId.toLowerCase())) {
         return false;
      }
      return !new ObjectId(ownerId).getDate().toInstant().isAfter(newestOwner);
   }

   private Set<String> readIds(final Set<String> names, final String collectionName) {
      return names.contains(collectionName) ? readIds(userDatabase, collectionName) : Set.of();
   }

   private Set<String> readIds(final MongoDatabase database, final String collectionName) {
      final Set<String> ids = new HashSet<>();
      for (final Document document : database.getCollection(collectionName).find().projection(Projections.include(ID))) {
         final Object id = document.get(ID);
         ids.add(id instanceof ObjectId objectId ? objectId.toHexString() : String.valueOf(id));
      }
      return ids;
   }
}
