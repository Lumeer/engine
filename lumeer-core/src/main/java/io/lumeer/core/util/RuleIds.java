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

package io.lumeer.core.util;

import io.lumeer.api.model.Rule;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class RuleIds {

   private RuleIds() {
   }

   /**
    * A new id for a rule, valid by {@link Rule#isValidId(String)}. Clients do not choose the ids of rules.
    */
   public static String generate() {
      return UUID.randomUUID().toString();
   }

   /**
    * The stored rules an update from a client keeps. Clients manage rules through their own endpoints, so the update
    * of a collection or a link type can only delete rules (older clients delete rules this way).
    *
    * @param storedRules
    *       the stored rules
    * @param rules
    *       the rules the client sent, null keeps all the stored rules
    */
   public static Map<String, Rule> keepStored(final Map<String, Rule> storedRules, final Map<String, Rule> rules) {
      final Map<String, Rule> kept = storedRules != null ? new HashMap<>(storedRules) : new HashMap<>();
      if (rules != null) {
         kept.keySet().retainAll(rules.keySet());
      }
      return kept;
   }
}
