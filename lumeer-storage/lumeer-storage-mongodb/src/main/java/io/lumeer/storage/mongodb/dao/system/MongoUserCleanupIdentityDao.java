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

import io.lumeer.api.model.UserCleanupIdentity;
import io.lumeer.storage.api.dao.UserCleanupIdentityDao;
import io.lumeer.storage.api.exception.StorageException;
import io.lumeer.storage.mongodb.codecs.UserCleanupIdentityCodec;

import com.mongodb.MongoException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class MongoUserCleanupIdentityDao extends MongoSystemScopedDao implements UserCleanupIdentityDao {

   private static final String COLLECTION_NAME = "userCleanupIdentities";

   @PostConstruct
   public void initDb() {
      createRepository();
   }

   @Override
   public void createRepository() {
      // records are found by their key, the collection needs no other index
      if (!database.listCollectionNames().into(new ArrayList<>()).contains(databaseCollectionName())) {
         database.createCollection(databaseCollectionName());
      }
   }

   @Override
   public UserCleanupIdentity upsert(final UserCleanupIdentity identity) {
      if (isBlank(identity.getAuthId())) {
         throw new StorageException("Cannot store user cleanup identity without an authentication id: " + identity);
      }
      try {
         databaseCollection().replaceOne(authIdFilter(identity.getAuthId()), identity, new ReplaceOptions().upsert(true));
         return identity;
      } catch (MongoException ex) {
         throw new StorageException("Cannot store user cleanup identity " + identity, ex);
      }
   }

   @Override
   public boolean markFailed(final String authId, final String error) {
      if (isBlank(authId)) {
         return false;
      }
      final Bson update = Updates.combine(
            Updates.set(UserCleanupIdentityCodec.STATE, UserCleanupIdentity.State.FAILED.name()),
            Updates.set(UserCleanupIdentityCodec.ERROR, error),
            Updates.set(UserCleanupIdentityCodec.UPDATED_AT, new Date()));
      try {
         return databaseCollection().updateOne(authIdFilter(authId), update).getMatchedCount() == 1;
      } catch (MongoException ex) {
         throw new StorageException("Cannot update user cleanup identity '" + authId + "'.", ex);
      }
   }

   @Override
   public List<UserCleanupIdentity> getAll() {
      return databaseCollection().find().sort(oldestFirst()).into(new ArrayList<>());
   }

   @Override
   public boolean remove(final String authId) {
      if (isBlank(authId)) {
         return false;
      }
      return databaseCollection().deleteOne(authIdFilter(authId)).getDeletedCount() == 1;
   }

   @Override
   public long removeAll() {
      return databaseCollection().deleteMany(Filters.empty()).getDeletedCount();
   }

   private static boolean isBlank(final String authId) {
      return authId == null || authId.isBlank();
   }

   private static Bson authIdFilter(final String authId) {
      return Filters.eq(UserCleanupIdentityCodec.ID, authId);
   }

   private static Bson oldestFirst() {
      return Sorts.ascending(UserCleanupIdentityCodec.CREATED_AT, UserCleanupIdentityCodec.ID);
   }

   String databaseCollectionName() {
      return COLLECTION_NAME;
   }

   MongoCollection<UserCleanupIdentity> databaseCollection() {
      return database.getCollection(databaseCollectionName(), UserCleanupIdentity.class);
   }
}
