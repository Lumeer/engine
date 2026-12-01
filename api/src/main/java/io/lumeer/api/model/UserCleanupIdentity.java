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

package io.lumeer.api.model;

import io.lumeer.api.adapter.ZonedDateTimeAdapter;
import io.lumeer.api.adapter.ZonedDateTimeDeserializer;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.time.ZonedDateTime;
import java.util.Objects;
import javax.xml.bind.annotation.adapters.XmlJavaTypeAdapter;

/**
 * An authentication identity of a user deleted by the user cleanup, kept until the identity is deleted as well.
 */
public class UserCleanupIdentity {

   public enum State {
      PENDING, FAILED
   }

   public static final String AUTH_ID = "authId";
   public static final String USER_ID = "userId";
   public static final String EMAIL = "email";
   public static final String STATE = "state";
   public static final String ERROR = "error";
   public static final String CREATED_AT = "createdAt";
   public static final String UPDATED_AT = "updatedAt";

   private final String authId;
   private final String userId;
   private final String email;
   private final State state;
   private final String error;

   @XmlJavaTypeAdapter(ZonedDateTimeAdapter.class)
   @JsonDeserialize(using = ZonedDateTimeDeserializer.class)
   private final ZonedDateTime createdAt;

   @XmlJavaTypeAdapter(ZonedDateTimeAdapter.class)
   @JsonDeserialize(using = ZonedDateTimeDeserializer.class)
   private final ZonedDateTime updatedAt;

   @JsonCreator
   public UserCleanupIdentity(
         @JsonProperty(AUTH_ID) final String authId,
         @JsonProperty(USER_ID) final String userId,
         @JsonProperty(EMAIL) final String email,
         @JsonProperty(STATE) final State state,
         @JsonProperty(ERROR) final String error,
         @JsonProperty(CREATED_AT) final ZonedDateTime createdAt,
         @JsonProperty(UPDATED_AT) final ZonedDateTime updatedAt) {
      this.authId = authId;
      this.userId = userId;
      this.email = email;
      this.state = state;
      this.error = error;
      this.createdAt = createdAt;
      this.updatedAt = updatedAt;
   }

   public String getAuthId() {
      return authId;
   }

   public String getUserId() {
      return userId;
   }

   public String getEmail() {
      return email;
   }

   public State getState() {
      return state;
   }

   public String getError() {
      return error;
   }

   public ZonedDateTime getCreatedAt() {
      return createdAt;
   }

   public ZonedDateTime getUpdatedAt() {
      return updatedAt;
   }

   @Override
   public boolean equals(final Object o) {
      if (this == o) {
         return true;
      }
      if (o == null || getClass() != o.getClass()) {
         return false;
      }
      final UserCleanupIdentity that = (UserCleanupIdentity) o;
      return Objects.equals(authId, that.authId);
   }

   @Override
   public int hashCode() {
      return Objects.hash(authId);
   }

   @Override
   public String toString() {
      return "UserCleanupIdentity{" +
            "authId='" + authId + '\'' +
            ", userId='" + userId + '\'' +
            ", state=" + state +
            ", error='" + error + '\'' +
            ", createdAt=" + createdAt +
            ", updatedAt=" + updatedAt +
            '}';
   }
}
