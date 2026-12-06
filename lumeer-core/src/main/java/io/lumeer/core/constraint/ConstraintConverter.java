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
package io.lumeer.core.constraint;

import io.lumeer.engine.api.data.DataDocument;

/**
 * Converts the stored value of an attribute whose constraint changed (see io.lumeer.datafilters.storage.AttributeConverter).
 */
@FunctionalInterface
public interface ConstraintConverter extends AutoCloseable {

   /**
    * @param document The stored data.
    * @return The changed value of the attribute, or null when it stays.
    */
   DataDocument getPatchDocument(final DataDocument document);

   default void close() {}
}
