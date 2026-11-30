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
package io.lumeer.storage.api;

import java.util.List;

/**
 * Finds and removes storage left behind by deleted organizations, projects, tables and link types.
 */
public interface StorageCleaner {

   enum OrphanKind {
      /** storage of an organization which is not stored anymore */
      ORGANIZATION(true),
      /** storage of a project which is not stored anymore */
      PROJECT(true),
      /** records of a table which is not stored anymore */
      TABLE_DATA(true),
      /** records of a link type which is not stored anymore */
      LINK_DATA(true),
      /** notifications of users about an organization which is not stored anymore */
      NOTIFICATIONS(false),
      /** scheduled notifications and actions in an organization which is not stored anymore */
      SCHEDULED_ACTIONS(false),
      /** records of files in a project which is not stored anymore, the owner is the id of the organization and of the project joined by a slash */
      FILE_ATTACHMENTS(false);

      private final boolean storage;

      OrphanKind(final boolean storage) {
         this.storage = storage;
      }

      /**
       * @return true when the orphan is a whole storage, false when it is a set of records in a shared storage
       */
      public boolean isStorage() {
         return storage;
      }
   }

   /**
    * @param kind
    *       what was left behind
    * @param name
    *       name of the storage
    * @param ownerId
    *       id of the deleted owner
    * @param count
    *       1 for a whole storage, number of records otherwise
    */
   record Orphan(OrphanKind kind, String name, String ownerId, long count) {
   }

   /**
    * Lists what was left behind by owners that are not stored anymore. Anything of a recently created owner
    * and storage that does not follow the naming of the engine is never listed.
    *
    * @return the orphans, empty when there are none
    */
   List<Orphan> findOrphans();

   /**
    * Removes the orphan, a whole storage with everything in it or the orphaned records of a shared storage.
    *
    * @param orphan
    *       orphan returned by {@link #findOrphans()}
    */
   void drop(Orphan orphan);
}
