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

import static io.lumeer.storage.mongodb.util.MongoFilters.idFilter;

import io.lumeer.api.model.User;
import io.lumeer.storage.api.dao.UserDao;
import io.lumeer.storage.api.exception.StorageException;
import io.lumeer.storage.mongodb.codecs.UserCodec;
import io.lumeer.storage.mongodb.util.MongoFilters;

import com.mongodb.MongoException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndReplaceOptions;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Updates;
import com.mongodb.client.result.DeleteResult;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class MongoUserDao extends MongoSystemScopedDao implements UserDao {

   private static final String COLLECTION_NAME = "users";

   private static final String GROUP_ORGANIZATION_ID = "organizationId";
   private static final String LEGACY_AUTH_ID = "authId";

   @PostConstruct
   public void checkRepository() {
      createUsersRepository();
   }

   public void createUsersRepository() {
      if (!database.listCollectionNames().into(new ArrayList<>()).contains(databaseCollectionName())) {
         database.createCollection(databaseCollectionName());
      }

      MongoCollection<Document> userCollection = database.getCollection(databaseCollectionName());
      userCollection.createIndex(Indexes.ascending(UserCodec.EMAIL), new IndexOptions().unique(true));
      userCollection.createIndex(Indexes.ascending(UserCodec.REFERRAL), new IndexOptions().unique(false));
      userCollection.createIndex(Indexes.ascending(UserCodec.AUTH_IDS), new IndexOptions().unique(false));
      userCollection.createIndex(Indexes.ascending(LEGACY_AUTH_ID), new IndexOptions().unique(false));
   }

   public void deleteUsersRepository() {
      database.getCollection(databaseCollectionName()).drop();
   }

   @Override
   public User createUser(final User user) {
      try {
         databaseCollection().insertOne(user);
         return user;
      } catch (MongoException ex) {
         throw new StorageException("Cannot create User " + user, ex);
      }
   }

   @Override
   public User updateUser(final String id, final User user) {
      FindOneAndReplaceOptions options = new FindOneAndReplaceOptions().returnDocument(ReturnDocument.AFTER).upsert(true);
      try {
         User returnedUser = databaseCollection().findOneAndReplace(idFilter(id), user, options);
         if (returnedUser == null) {
            throw new StorageException("User '" + id + "' has not been updated.");
         }
         return returnedUser;
      } catch (MongoException ex) {
         throw new StorageException("Cannot update user " + user, ex);
      }
   }

   @Override
   public User updateUserTimeZone(final String id, final String timeZone) {
      FindOneAndUpdateOptions options = new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER);
      try {
         User returnedUser = databaseCollection().findOneAndUpdate(idFilter(id), Updates.set(User.TIME_ZONE, timeZone), options);
         if (returnedUser == null) {
            throw new StorageException("User '" + id + "' has not been updated.");
         }
         return returnedUser;
      } catch (MongoException ex) {
         throw new StorageException("Cannot update user '" + id + "': ", ex);
      }
   }

   @Override
   public void deleteUser(final String id) {
      DeleteResult result = databaseCollection().deleteOne(idFilter(id));
      if (result.getDeletedCount() != 1) {
         throw new StorageException("User '" + id + "' has not been deleted.");
      }
   }

   @Override
   public User getUserByEmail(final String email) {
      Bson emailFilter = Filters.or(Filters.eq(UserCodec.EMAIL, email), Filters.eq(UserCodec.EMAIL, email.toLowerCase()));

      return databaseCollection().find(emailFilter).first();
   }

   @Override
   public List<User> getUsersByEmails(final Set<String> emails) {
      if (emails.isEmpty()) {
         return Collections.emptyList();
      }
      Bson emailFilter = Filters.or(Filters.in(UserCodec.EMAIL, emails), Filters.eq(UserCodec.EMAIL, emails.stream().map(String::toLowerCase).collect(Collectors.toSet())));

      return databaseCollection().find(emailFilter).into(new ArrayList<>());
   }

   @Override
   public long getReferralsCount(final String referral) {
      Bson referralFilter = Filters.eq(UserCodec.REFERRAL, referral);

      return databaseCollection().countDocuments(referralFilter);
   }

   @Override
   public User getUserByAuthId(final String authId) {
      Bson authIdFilter = Filters.eq(UserCodec.AUTH_IDS, authId);

      return databaseCollection().find(authIdFilter).first();
   }

   @Override
   public User getUserById(final String id) {
      return databaseCollection().find(idFilter(id)).first();
   }

   @Override
   public List<User> getUserByIds(final Set<String> ids) {
      Bson filter = MongoFilters.idsFilter(ids);
      if (filter == null) {
         return Collections.emptyList();
      }
      return databaseCollection().find(filter).into(new ArrayList<>());
   }

   @Override
   public List<User> getAllUsers(final String organizationId) {
      return databaseCollection().find(organizationIdFilter(organizationId)).into(new ArrayList<>());
   }

   @Override
   public List<User> getAllUsers() {
      return databaseCollection().find().into(new ArrayList<>());
   }

   @Override
   public long getAllUsersCount(final String organizationId) {
      return databaseCollection().countDocuments(organizationIdFilter(organizationId));
   }

   @Override
   public void removeOrganization(final String organizationId) {
      try {
         rawCollection().updateMany(Filters.eq(UserCodec.ORGANIZATIONS, organizationId), Updates.pull(UserCodec.ORGANIZATIONS, organizationId));
         rawCollection().updateMany(
               Filters.elemMatch(UserCodec.ALL_GROUPS, Filters.eq(GROUP_ORGANIZATION_ID, organizationId)),
               Updates.pull(UserCodec.ALL_GROUPS, new Document(GROUP_ORGANIZATION_ID, organizationId)));
      } catch (MongoException ex) {
         throw new StorageException("Cannot remove organization '" + organizationId + "' from users.", ex);
      }
   }

   @Override
   public long removeOrganizationsAndConvertLegacy(final Set<String> organizationIds) {
      final List<String> ids = organizationIds.stream().filter(id -> id != null).collect(Collectors.toList());
      try {
         // the legacy users are read with the organizations of their groups only, whatever their organizations list holds
         final Document groups = new Document("$cond", Arrays.asList(new Document("$isArray", "$" + UserCodec.ALL_GROUPS), "$" + UserCodec.ALL_GROUPS, List.of()));
         final Document groupIds = new Document("$map", new Document("input", groups).append("as", "group").append("in", "$$group." + GROUP_ORGANIZATION_ID));
         final Document stringIds = new Document("$filter", new Document("input", groupIds).append("as", "id")
                                                                                             .append("cond", new Document("$eq", Arrays.asList(new Document("$type", "$$id"), "string"))));
         final Document keptIds = new Document("$setDifference", Arrays.asList(stringIds, new Document("$literal", ids)));
         long modified = rawCollection().updateMany(
               Filters.exists(UserCodec.ALL_GROUPS),
               List.of(new Document("$set", new Document(UserCodec.ORGANIZATIONS, keptIds)), new Document("$unset", UserCodec.ALL_GROUPS))
         ).getModifiedCount();

         if (!ids.isEmpty()) {
            modified += rawCollection().updateMany(
                  Filters.and(Filters.in(UserCodec.ORGANIZATIONS, ids), Filters.exists(UserCodec.ALL_GROUPS, false)),
                  Updates.pullAll(UserCodec.ORGANIZATIONS, ids)
            ).getModifiedCount();
         }
         return modified;
      } catch (MongoException ex) {
         throw new StorageException("Cannot remove organizations from users.", ex);
      }
   }

   @Override
   public Set<String> getReferencedOrganizationIds() {
      final Set<String> organizationIds = new HashSet<>();
      rawCollection().find().projection(Projections.include(UserCodec.ORGANIZATIONS, UserCodec.ALL_GROUPS)).forEach(document -> {
         final boolean legacy = document.containsKey(UserCodec.ALL_GROUPS);
         final Object values = document.get(legacy ? UserCodec.ALL_GROUPS : UserCodec.ORGANIZATIONS);
         if (values instanceof List) {
            ((List<?>) values).stream()
                              .map(value -> legacy && value instanceof Document ? ((Document) value).get(GROUP_ORGANIZATION_ID) : value)
                              .filter(value -> value instanceof String)
                              .forEach(value -> organizationIds.add((String) value));
         }
      });
      return organizationIds;
   }

   @Override
   public boolean deleteUserWithoutOrganizations(final String userId) {
      if (userId == null || !ObjectId.isValid(userId)) {
         return false;
      }
      // equality with null matches a missing field, and also a list holding a null, which the missing first element rules out
      final Bson noOrganizations = Filters.and(
            Filters.exists(UserCodec.ORGANIZATIONS + ".0", false),
            Filters.or(Filters.eq(UserCodec.ORGANIZATIONS, null), Filters.size(UserCodec.ORGANIZATIONS, 0)));
      final Bson filter = Filters.and(idFilter(userId), Filters.exists(UserCodec.ALL_GROUPS, false), noOrganizations);
      try {
         return rawCollection().deleteOne(filter).getDeletedCount() == 1;
      } catch (MongoException ex) {
         throw new StorageException("Cannot delete user '" + userId + "'.", ex);
      }
   }

   @Override
   public boolean existsUserWithAuthId(final String authId) {
      if (authId == null || authId.isBlank()) {
         return false;
      }
      return exists(Filters.or(Filters.eq(UserCodec.AUTH_IDS, authId), Filters.eq(LEGACY_AUTH_ID, authId)));
   }

   @Override
   public boolean existsUserWithEmail(final String normalizedEmail) {
      if (normalizedEmail == null || normalizedEmail.isBlank()) {
         return false;
      }
      return exists(Filters.regex(UserCodec.EMAIL, "^" + Pattern.quote(normalizedEmail) + "$", "i"));
   }

   private boolean exists(final Bson filter) {
      return rawCollection().find(filter).projection(Projections.include(UserCodec.ID)).first() != null;
   }

   @Override
   public Set<String> getUserAuthIds(final String userId) {
      final Set<String> authIds = new HashSet<>();
      if (userId == null || !ObjectId.isValid(userId)) {
         return authIds;
      }
      final Document document = rawCollection().find(idFilter(userId)).projection(Projections.include(UserCodec.AUTH_IDS, LEGACY_AUTH_ID)).first();
      if (document != null) {
         final List<Object> values = new ArrayList<>();
         if (document.get(UserCodec.AUTH_IDS) instanceof List) {
            values.addAll((List<?>) document.get(UserCodec.AUTH_IDS));
         }
         values.add(document.get(LEGACY_AUTH_ID));
         values.stream()
               .filter(value -> value instanceof String && !((String) value).isBlank())
               .forEach(value -> authIds.add((String) value));
      }
      return authIds;
   }

   private Bson organizationIdFilter(final String organizationId) {
      return Filters.or(
            Filters.in(UserCodec.ORGANIZATIONS, organizationId),
            Filters.elemMatch(UserCodec.ALL_GROUPS, Filters.eq(GROUP_ORGANIZATION_ID, organizationId))
      );
   }

   String databaseCollectionName() {
      return COLLECTION_NAME;
   }

   MongoCollection<User> databaseCollection() {
      return database.getCollection(databaseCollectionName(), User.class);
   }

   private MongoCollection<Document> rawCollection() {
      return database.getCollection(databaseCollectionName());
   }
}
