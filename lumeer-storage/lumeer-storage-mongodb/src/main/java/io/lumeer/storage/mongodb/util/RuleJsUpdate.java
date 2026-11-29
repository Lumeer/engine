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

package io.lumeer.storage.mongodb.util;

import static io.lumeer.storage.mongodb.util.MongoFilters.idFilter;

import io.lumeer.api.model.Rule;
import io.lumeer.api.model.rule.BlocklyRule;
import io.lumeer.storage.mongodb.codecs.RuleCodec;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Updates;
import org.bson.Document;
import org.bson.conversions.Bson;

/**
 * Writes the code of a rule of a collection or a link type, only when it still is the original code.
 */
public final class RuleJsUpdate {

   private RuleJsUpdate() {
   }

   /**
    * Sets the code of the rule and increments the version, only when the rule still has the original code.
    *
    * @param collection
    *       the database collection of the collections or link types
    * @param rulesField
    *       the field with the rules
    * @param versionField
    *       the field with the version
    * @return whether the code was written
    */
   public static boolean update(final MongoCollection<Document> collection, final String rulesField, final String versionField, final String id, final String ruleId, final String originalJs, final String js) {
      if (Rule.isValidId(ruleId)) {
         final String path = rulesField + "." + ruleId + "." + RuleCodec.CONFIGURATION + "." + BlocklyRule.BLOCKLY_JS;
         final Bson filter = Filters.and(idFilter(id), Filters.eq(path, originalJs));
         final Bson update = Updates.combine(Updates.set(path, js), Updates.inc(versionField, 1L));
         return collection.updateOne(filter, update).getModifiedCount() == 1;
      }

      // a field path cannot address the rule: write all the rules, unless the document changed since it was read
      final Document stored = collection.find(idFilter(id)).projection(Projections.include(rulesField, versionField)).first();
      final Document rules = stored != null ? stored.get(rulesField, Document.class) : null;
      final Document rule = rules != null ? rules.get(ruleId, Document.class) : null;
      final Document configuration = rule != null ? rule.get(RuleCodec.CONFIGURATION, Document.class) : null;
      if (configuration == null || !originalJs.equals(configuration.get(BlocklyRule.BLOCKLY_JS))) {
         return false;
      }
      configuration.put(BlocklyRule.BLOCKLY_JS, js);

      final Bson filter = Filters.and(idFilter(id), Filters.eq(versionField, stored.get(versionField)));
      final Bson update = Updates.combine(Updates.set(rulesField, rules), Updates.inc(versionField, 1L));
      return collection.updateOne(filter, update).getModifiedCount() == 1;
   }
}
