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

import static org.assertj.core.api.Assertions.assertThat;

import io.lumeer.api.model.Rule;
import io.lumeer.engine.api.data.DataDocument;

import org.junit.jupiter.api.Test;

import java.util.Map;

public class RuleIdsTest {

   private static final String OLD_ID = "1609919287010:0.04789023169553741";

   private static Rule rule(final String name) {
      return new Rule(name, Rule.RuleType.BLOCKLY, Rule.RuleTiming.CREATE, new DataDocument());
   }

   @Test
   public void validIds() {
      assertThat(Rule.isValidId("1732870000000a1b2c3d4ea")).isTrue();
      assertThat(Rule.isValidId("Rule 1:2")).isTrue();
      assertThat(Rule.isValidId(OLD_ID)).isFalse();
      assertThat(Rule.isValidId("$rule")).isFalse();
      assertThat(Rule.isValidId("")).isFalse();
      assertThat(Rule.isValidId(null)).isFalse();
   }

   @Test
   public void generatesValidIds() {
      String id = RuleIds.generate();
      assertThat(Rule.isValidId(id)).isTrue();
      assertThat(RuleIds.generate()).isNotEqualTo(id);
   }

   @Test
   public void keepsTheStoredRules() {
      Rule stored1 = rule("stored 1");
      Rule stored2 = rule("stored 2");
      Map<String, Rule> stored = Map.of(OLD_ID, stored1, "r2", stored2);

      // a client sending no rules keeps them all
      assertThat(RuleIds.keepStored(stored, null)).containsExactlyInAnyOrderEntriesOf(stored);
      // new and changed rules from a client are ignored
      assertThat(RuleIds.keepStored(stored, Map.of(OLD_ID, rule("changed"), "r2", stored2, "new", rule("new"))))
            .containsExactlyInAnyOrderEntriesOf(stored);
      // a rule the client left out is deleted
      assertThat(RuleIds.keepStored(stored, Map.of("r2", rule("changed")))).containsExactly(Map.entry("r2", stored2));
      assertThat(RuleIds.keepStored(null, Map.of("new", rule("new")))).isEmpty();
   }
}
