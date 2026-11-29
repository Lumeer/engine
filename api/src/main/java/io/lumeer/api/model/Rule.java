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
import io.lumeer.api.exception.InsaneObjectException;
import io.lumeer.api.model.rule.CronRule;
import io.lumeer.engine.api.data.DataDocument;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.Date;
import java.util.Objects;
import java.util.Set;
import javax.xml.bind.annotation.adapters.XmlJavaTypeAdapter;

public class Rule implements HealthChecking {

   public static final String NAME = "name";
   public static final String TYPE = "type";
   public static final String TIMING = "timing";
   public static final String CONFIGURATION = "configuration";

   public enum RuleType {
      AUTO_LINK, BLOCKLY, ZAPIER, CRON, WIZARD
   }

   public enum RuleTiming {
      CREATE, UPDATE, CREATE_UPDATE, DELETE, CREATE_DELETE, UPDATE_DELETE, ALL
   }

   @JsonIgnore
   private String id;

   private String name;
   private RuleType type;
   private RuleTiming timing;

   @XmlJavaTypeAdapter(ZonedDateTimeAdapter.class)
   @JsonDeserialize(using = ZonedDateTimeDeserializer.class)
   @JsonIgnore
   private ZonedDateTime createdAt;
   protected DataDocument configuration;

   @JsonCreator
   public Rule(@JsonProperty(NAME) final String name, @JsonProperty(TYPE) final RuleType type, @JsonProperty(TIMING) final RuleTiming timing, @JsonProperty(CONFIGURATION) final DataDocument configuration) {
      this.name = name;
      this.type = type;
      this.timing = timing;
      this.configuration = configuration;
   }

   /**
    * Whether a new rule can have the id: not empty, without a dot and not starting with a dollar sign, so that a field
    * path can address the rule in the database. Old rules may have ids like 1609919287010:0.04789023169553741.
    */
   public static boolean isValidId(final String id) {
      return id != null && !id.isEmpty() && !id.contains(".") && !id.startsWith("$");
   }

   public Rule(Rule rule) {
      this.name = rule.name;
      this.type = rule.type;
      this.timing = rule.timing;
      this.configuration = new DataDocument(rule.configuration);
   }

   public String getName() {
      return name;
   }

   public void setName(final String name) {
      this.name = name;
   }

   public RuleType getType() {
      return type;
   }

   public void setType(final RuleType type) {
      this.type = type;
   }

   public String getId() {
      return id;
   }

   public void setId(final String id) {
      this.id = id;
   }

   public ZonedDateTime getCreatedAt() {
      return createdAt;
   }

   public void setCreatedAt(final ZonedDateTime createdAt) {
      if (createdAt != null) {
         var date = new Date(createdAt.toInstant().toEpochMilli());
         this.createdAt = ZonedDateTime.ofInstant(date.toInstant(), ZoneOffset.UTC);
      } else {
         this.createdAt = null;
      }
   }

   @Override
   public String toString() {
      return "Rule{" +
            "name=" + name +
            ", type=" + type +
            ", timing=" + timing +
            ", configuration=" + configuration +
            '}';
   }

   @Override
   public boolean equals(final Object o) {
      if (this == o) {
         return true;
      }
      if (o == null || getClass() != o.getClass()) {
         return false;
      }
      final Rule rule = (Rule) o;
      return Objects.equals(name, rule.name) && type == rule.type && timing == rule.timing && Objects.equals(configuration, rule.configuration);
   }

   @Override
   public int hashCode() {
      return Objects.hash(name, type, timing, configuration);
   }

   public RuleTiming getTiming() {
      return timing;
   }

   public void setTiming(final RuleTiming timing) {
      this.timing = timing;
   }

   public DataDocument getConfiguration() {
      return configuration;
   }

   public void setConfiguration(final DataDocument configuration) {
      this.configuration = configuration;
   }

   public void checkConfiguration(final Rule originalRule) {
      parseConfiguration();
      keepInternalConfiguration(originalRule);

      if (shouldResetCreatedAt(originalRule)) {
         setCreatedAt(ZonedDateTime.now());
      }
   }

   private void parseConfiguration() {
      switch (getType()) {
         case CRON:
            setConfiguration(CronRule.parseConfiguration(getConfiguration()));
            break;
      }
   }

   private boolean shouldResetCreatedAt(Rule originalRule) {
      if (originalRule == null || originalRule.getType() != getType()) {
         return true;
      }

      switch (getType()) {
         case CRON:
            return new CronRule(this).shouldResetCreatedAt(new CronRule(originalRule));
         default:
            return false;
      }
   }

   private void keepInternalConfiguration(Rule originalRule) {
      if (originalRule == null) {
         return;
      }

      setCreatedAt(originalRule.getCreatedAt());

      Set<String> keys;
      switch (getType()) {
         case CRON:
            keys = CronRule.internalConfigurationKeys();
            break;
         default:
            keys = Collections.emptySet();
      }

      keys.forEach(key -> {
         if (originalRule.getConfiguration().containsKey(key)) {
            getConfiguration().put(key, originalRule.getConfiguration().get(key));
         }
      });
   }

   @Override
   public void checkHealth() throws InsaneObjectException {
      checkStringLength("name", name, MAX_STRING_LENGTH);
   }
}
