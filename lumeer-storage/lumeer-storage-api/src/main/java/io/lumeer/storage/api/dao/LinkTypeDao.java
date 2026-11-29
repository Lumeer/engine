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

package io.lumeer.storage.api.dao;

import io.lumeer.api.model.LinkType;
import io.lumeer.storage.api.query.SearchSuggestionQuery;

import java.util.Collection;
import java.util.List;

public interface LinkTypeDao extends ProjectScopedDao {

   LinkType createLinkType(LinkType linkType);

   LinkType updateLinkType(String id, LinkType linkType, LinkType originalLinkType);

   LinkType updateLinkType(final String id, final LinkType linkType, final LinkType originalLinkType, final boolean sendPushNotification);

   /**
    * Sets the code of a rule, only when it still is [originalJs] (an automation code migration); returns whether it was set.
    */
   boolean updateRuleJs(String id, String ruleId, String originalJs, String js);

   /**
    * Moves a rule to the key [newRuleId] and sets its code, only when the code still is [originalJs] (an automation code migration).
    * Action buttons that run the rule follow it. Returns whether the rule was moved.
    */
   boolean renameRuleWithJs(String id, String ruleId, String newRuleId, String originalJs, String js);

   /**
    * Sets the code of an attribute function, only when it still is [originalJs] (an automation code migration); returns whether it was set.
    */
   boolean updateFunctionJs(String id, String attributeId, String originalJs, String js);

   void deleteLinkType(String id);

   void deleteLinkTypesByCollectionId(String collectionId);

   LinkType getLinkType(String id);

   List<LinkType> getAllLinkTypes();

   List<LinkType> getLinkTypesByCollectionId(String collectionId);

   List<LinkType> getLinkTypesByIds(Collection<String> ids);

   List<LinkType> getLinkTypes(SearchSuggestionQuery query);

   List<LinkType> getLinkTypesByAttributes(SearchSuggestionQuery query);

   LinkType bookAttributesNum(String id, LinkType linkType, int count);

}
