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

import io.lumeer.api.model.rule.BlocklyRule;
import io.lumeer.storage.mongodb.codecs.AttributeCodec;
import io.lumeer.storage.mongodb.codecs.ConstraintCodec;
import io.lumeer.storage.mongodb.codecs.RuleCodec;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.util.ArrayList;
import java.util.List;

/**
 * Moves a rule of a collection or link type to a new key and sets its code, for an automation code migration.
 * Old rule keys contain dots, which no update path can address, so the whole rules document is replaced. The write
 * happens only when the stored rules are still the ones read here.
 */
public final class MongoRuleRename {

   private static final String RULES = "rules";
   private static final String ATTRIBUTES = "attributes";
   private static final String VERSION = "version";
   /** the rule an action button runs, in the configuration of its attribute's constraint */
   private static final String ACTION_RULE = "rule";

   private MongoRuleRename() {
   }

   /**
    * @return whether the rule was moved; false when its code no longer is [originalJs], the new key is taken or the rules changed meanwhile
    */
   public static boolean renameRuleWithJs(final MongoCollection<Document> collection, final Bson idFilter, final String ruleId, final String newRuleId, final String originalJs, final String js) {
      final Document stored = collection.find(idFilter).projection(Projections.include(RULES, ATTRIBUTES)).first();
      final Document rules = stored != null ? stored.get(RULES, Document.class) : null;
      if (rules == null || rules.containsKey(newRuleId) || !(rules.get(ruleId) instanceof Document rule)
            || !(rule.get(RuleCodec.CONFIGURATION) instanceof Document configuration) || !originalJs.equals(configuration.get(BlocklyRule.BLOCKLY_JS))) {
         return false;
      }

      // keeps the order of the rules and of the fields of the rule
      final Document newRules = new Document();
      rules.forEach((key, value) -> {
         if (key.equals(ruleId)) {
            final Document newConfiguration = new Document(configuration);
            newConfiguration.put(BlocklyRule.BLOCKLY_JS, js);
            final Document newRule = new Document(rule);
            newRule.put(RuleCodec.CONFIGURATION, newConfiguration);
            newRules.put(newRuleId, newRule);
         } else {
            newRules.put(key, value);
         }
      });

      final List<Bson> updates = new ArrayList<>(List.of(Updates.set(RULES, newRules), Updates.inc(VERSION, 1L)));
      final UpdateOptions options = new UpdateOptions();
      if (hasActionWithRule(stored, ruleId)) {
         final String actionRule = AttributeCodec.CONSTRAINT + "." + ConstraintCodec.CONFIG + "." + ACTION_RULE;
         updates.add(Updates.set(ATTRIBUTES + ".$[action]." + actionRule, newRuleId));
         options.arrayFilters(List.of(Filters.eq("action." + actionRule, ruleId)));
      }
      return collection.updateOne(Filters.and(idFilter, Filters.eq(RULES, rules)), Updates.combine(updates), options).getModifiedCount() == 1;
   }

   private static boolean hasActionWithRule(final Document stored, final String ruleId) {
      if (!(stored.get(ATTRIBUTES) instanceof List<?> attributes)) {
         return false;
      }
      return attributes.stream().anyMatch(attribute -> attribute instanceof Document attributeDocument
            && attributeDocument.get(AttributeCodec.CONSTRAINT) instanceof Document constraint
            && constraint.get(ConstraintCodec.CONFIG) instanceof Document config
            && ruleId.equals(config.get(ACTION_RULE)));
   }
}
