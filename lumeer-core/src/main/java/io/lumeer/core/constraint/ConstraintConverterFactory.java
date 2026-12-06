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

import io.lumeer.api.model.Attribute;

/**
 * Creates the converters of stored values when an attribute constraint changes; the conversions are in data-filters
 * (io.lumeer.datafilters.storage.AttributeConverter).
 */
public class ConstraintConverterFactory {

   private final ConstraintManager constraintManager;
   private final String userLocale;

   public ConstraintConverterFactory(final ConstraintManager constraintManager, final String userLocale) {
      this.constraintManager = constraintManager;
      this.userLocale = userLocale;
   }

   /**
    * @return The converter of values from the constraint of fromAttribute to the one of toAttribute, null when the values stay.
    */
   public ConstraintConverter getConstraintConverter(final Attribute fromAttribute, final Attribute toAttribute) {
      return ConstraintValues.converter(constraintManager.getStorage(), userLocale, fromAttribute, toAttribute);
   }
}
