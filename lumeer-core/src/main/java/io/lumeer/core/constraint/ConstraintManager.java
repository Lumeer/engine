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
import io.lumeer.api.model.AttributeFilter;
import io.lumeer.api.model.Collection;
import io.lumeer.api.model.ConditionValue;
import io.lumeer.api.model.Constraint;
import io.lumeer.api.model.LinkType;
import io.lumeer.api.model.Query;
import io.lumeer.api.model.common.Resource;
import io.lumeer.api.util.ResourceUtils;
import io.lumeer.core.facade.configuration.DefaultConfigurationProducer;
import io.lumeer.datafilters.storage.ValueStorage;
import io.lumeer.engine.api.data.DataDocument;

import org.apache.commons.lang3.StringUtils;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/**
 * Encodes attribute values to the types they are stored with and decodes stored values for clients. The logic is in
 * data-filters (io.lumeer.datafilters.storage.ValueStorage); ConstraintValues (Kotlin) takes the Java values apart and builds them.
 */
public class ConstraintManager {

   /**
    * Locale that will be passed to all constraints.
    */
   private Locale locale;

   private static final ValueStorage DECODING_STORAGE = ConstraintValues.storage(Locale.ROOT);

   private ValueStorage storage;

   private DateTimeFormatter dateDecoder;

   /**
    * Obtains a default instance of ConstraintManager configured according to system properties.
    *
    * @param configurationProducer A provider of configuration.
    * @return The default ConstraintManager
    */
   public static ConstraintManager getInstance(final DefaultConfigurationProducer configurationProducer) {
      final ConstraintManager constraintManager = new ConstraintManager();
      final String locale = configurationProducer.get(DefaultConfigurationProducer.LOCALE);

      if (StringUtils.isNotEmpty(locale)) {
         constraintManager.setLocale(Locale.forLanguageTag(locale));
      } else {
         constraintManager.setLocale(Locale.getDefault());
      }

      return constraintManager;
   }

   /**
    * Sets the user's locale.
    *
    * @return The user's locale.
    */
   public Locale getLocale() {
      return locale;
   }

   /**
    * Gets the currently used locale.
    *
    * @param locale The currently used locale.
    */
   public void setLocale(final Locale locale) {
      this.locale = locale;
      this.storage = ConstraintValues.storage(locale);
      this.dateDecoder = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ", locale);
   }

   private void checkLocale() {
      if (locale == null) {
         throw new IllegalStateException("No locale was set in ConstraintManager. Please use function setLocale() so it can encode correctly.");
      }
   }

   /**
    * Encodes the given value to a data type suitable for database storage based on current constraints configuration.
    *
    * @param value The value to convert.
    * @return The same value with changed data type.
    */
   public Object encode(final Object value) {
      checkLocale();
      return storage.encodeValue(value);
   }

   public Object encode(final Object value, final Constraint constraint) {
      checkLocale();
      return storage.encodeValue(value, constraint != null, typeName(constraint), false);
   }

   public Object encodeForFce(final Object value, final Constraint constraint) {
      checkLocale();
      return storage.encodeValue(value, constraint != null, typeName(constraint), true);
   }

   public Object decode(final Object value, final Constraint constraint) {
      // decoding does not depend on the locale and worked without one
      final ValueStorage storage = this.storage != null ? this.storage : DECODING_STORAGE;
      return storage.decodeValue(value, constraint != null, typeName(constraint));
   }

   private static String typeName(final Constraint constraint) {
      return constraint != null && constraint.getType() != null ? constraint.getType().name() : null;
   }

   ValueStorage getStorage() {
      return storage;
   }

   private Map<String, Constraint> getConstraints(final Collection collection) {
      if (collection == null) {
         return Collections.emptyMap();
      }
      return collection.getAttributes()
                       .stream()
                       .filter(attr -> attr.getId() != null && attr.getConstraint() != null)
                       .collect(Collectors.toMap(Attribute::getId, Attribute::getConstraint));
   }

   public Query encodeQuery(final Query query, final List<Collection> collections, final List<LinkType> linkTypes) {
      var queryCopy = new Query(new ArrayList<>(query.getStems()), query.getFulltexts(), query.getPage(), query.getPageSize());
      this.processQuery(queryCopy, collections, linkTypes, this::encode);
      return queryCopy;
   }

   public Query encodeQuery(final Query query, final Map<String, Collection> collectionsMap, final Map<String, LinkType> linkTypesMap) {
      var queryCopy = new Query(new ArrayList<>(query.getStems()), query.getFulltexts(), query.getPage(), query.getPageSize());
      this.processQuery(queryCopy, collectionsMap, linkTypesMap, this::encode);
      return queryCopy;
   }

   public Query decodeQuery(final Query query, final List<Collection> collections, final List<LinkType> linkTypes) {
      var queryCopy = new Query(new ArrayList<>(query.getStems()), query.getFulltexts(), query.getPage(), query.getPageSize());
      this.processQuery(queryCopy, collections, linkTypes, this::decode);
      return queryCopy;
   }

   public Query decodeQuery(final Query query, final Map<String, Collection> collectionsMap, final Map<String, LinkType> linkTypesMap) {
      var queryCopy = new Query(new ArrayList<>(query.getStems()), query.getFulltexts(), query.getPage(), query.getPageSize());
      this.processQuery(queryCopy, collectionsMap, linkTypesMap, this::decode);
      return queryCopy;
   }

   private void processQuery(final Query query, final List<Collection> collections, final List<LinkType> linkTypes, final BiFunction<Object, Constraint, Object> processor) {
      Map<String, Collection> collectionsMap = collections.stream().collect(Collectors.toMap(Resource::getId, c -> c));
      Map<String, LinkType> linkTypesMap = linkTypes.stream().collect(Collectors.toMap(LinkType::getId, c -> c));

      processQuery(query, collectionsMap, linkTypesMap, processor);
   }

   private void processQuery(final Query query, final Map<String, Collection> collectionsMap, final Map<String, LinkType> linkTypesMap, final BiFunction<Object, Constraint, Object> processor) {
      query.getAttributeFilters().forEach(filter -> {
         var collection = collectionsMap.get(filter.getCollectionId());
         if (collection != null) {
            var constraint = ResourceUtils.findConstraint(collection.getAttributes(), filter.getAttributeId());
            processAttributeFilter(constraint, filter, processor);
         }
      });

      query.getLinkAttributeFilters().forEach(filter -> {
         var linkType = linkTypesMap.get(filter.getLinkTypeId());
         if (linkType != null) {
            var constraint = ResourceUtils.findConstraint(linkType.getAttributes(), filter.getAttributeId());
            processAttributeFilter(constraint, filter, processor);
         }
      });
   }

   private void processAttributeFilter(final Constraint constraint, final AttributeFilter filter, final BiFunction<Object, Constraint, Object> processor) {
      var conditionValues = filter.getConditionValues().stream().map(f -> {
         if (f.getValue() != null) {
            return new ConditionValue(processor.apply(f.getValue(), constraint));
         }
         return f;
      }).collect(Collectors.toList());

      filter.setConditionValues(conditionValues);
   }

   public DataDocument encodeDataTypes(final Collection collection, final DataDocument data) {
      return processData(data, getConstraints(collection), this::encode);
   }

   public DataDocument encodeDataTypesForFce(final Collection collection, final DataDocument data) {
      return processData(data, getConstraints(collection), this::encodeForFce);
   }

   public DataDocument decodeDataTypes(final Collection collection, final DataDocument data) {
      return processData(data, getConstraints(collection), this::decode);
   }

   private Map<String, Constraint> getConstraints(final LinkType linkType) {
      if (linkType == null) {
         return Collections.emptyMap();
      }
      return linkType.getAttributes()
                     .stream()
                     .filter(attr -> attr.getId() != null && attr.getConstraint() != null)
                     .collect(Collectors.toMap(Attribute::getId, Attribute::getConstraint));
   }

   public DataDocument encodeDataTypes(final LinkType linkType, final DataDocument data) {
      return processData(data, getConstraints(linkType), this::encode);
   }

   public DataDocument encodeDataTypesForFce(final LinkType linkType, final DataDocument data) {
      return processData(data, getConstraints(linkType), this::encodeForFce);
   }

   public DataDocument decodeDataTypes(final LinkType linkType, final DataDocument data) {
      return processData(data, getConstraints(linkType), this::decode);
   }

   private DataDocument processData(final DataDocument data, final Map<String, Constraint> constraints, final BiFunction<Object, Constraint, Object> processor) {
      if (data == null) {
         return null;
      }

      final DataDocument newData = new DataDocument();

      data.keySet().forEach(key -> {
         if (!DataDocument.ID.equals(key)) {
            newData.put(key, processor.apply(data.get(key), constraints.get(key)));
         } else {
            newData.put(key, data.get(key));
         }
      });

      return newData;
   }

   public DateTimeFormatter getDateDecoder() {
      return dateDecoder;
   }

   public boolean isNumber(final String value) {
      return storage.isNumber(value);
   }

}
