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

package io.lumeer.storage.mongodb.codecs;

import io.lumeer.api.model.UserCleanupIdentity;

import org.bson.BsonReader;
import org.bson.BsonWriter;
import org.bson.Document;
import org.bson.codecs.Codec;
import org.bson.codecs.DecoderContext;
import org.bson.codecs.EncoderContext;
import org.bson.codecs.configuration.CodecRegistry;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Date;

public class UserCleanupIdentityCodec implements Codec<UserCleanupIdentity> {

   // the authentication id is the key of the record
   public static final String ID = "_id";
   public static final String USER_ID = "userId";
   public static final String EMAIL = "email";
   public static final String STATE = "state";
   public static final String ERROR = "error";
   public static final String CREATED_AT = "createdAt";
   public static final String UPDATED_AT = "updatedAt";

   private final Codec<Document> documentCodec;

   public UserCleanupIdentityCodec(final CodecRegistry registry) {
      this.documentCodec = registry.get(Document.class);
   }

   @Override
   public UserCleanupIdentity decode(final BsonReader bsonReader, final DecoderContext decoderContext) {
      Document bson = documentCodec.decode(bsonReader, decoderContext);

      String authId = bson.getString(ID);
      String userId = bson.getString(USER_ID);
      String email = bson.getString(EMAIL);
      String state = bson.getString(STATE);
      String error = bson.getString(ERROR);

      return new UserCleanupIdentity(authId, userId, email, state != null ? UserCleanupIdentity.State.valueOf(state) : null, error,
            toZonedDateTime(bson.getDate(CREATED_AT)), toZonedDateTime(bson.getDate(UPDATED_AT)));
   }

   @Override
   public void encode(final BsonWriter bsonWriter, final UserCleanupIdentity identity, final EncoderContext encoderContext) {
      Document bson = new Document(ID, identity.getAuthId())
            .append(USER_ID, identity.getUserId())
            .append(EMAIL, identity.getEmail())
            .append(STATE, identity.getState() != null ? identity.getState().name() : null)
            .append(ERROR, identity.getError())
            .append(CREATED_AT, toDate(identity.getCreatedAt()))
            .append(UPDATED_AT, toDate(identity.getUpdatedAt()));

      documentCodec.encode(bsonWriter, bson, encoderContext);
   }

   @Override
   public Class<UserCleanupIdentity> getEncoderClass() {
      return UserCleanupIdentity.class;
   }

   private static ZonedDateTime toZonedDateTime(final Date date) {
      return date != null ? ZonedDateTime.ofInstant(date.toInstant(), ZoneOffset.UTC) : null;
   }

   private static Date toDate(final ZonedDateTime dateTime) {
      return dateTime != null ? Date.from(dateTime.toInstant()) : null;
   }
}
