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
package io.lumeer.datafilters.parity

import io.lumeer.datafilters.constraint.createConstraint
import io.lumeer.datafilters.model.Attribute
import io.lumeer.datafilters.model.AttributeFilter
import io.lumeer.datafilters.model.AttributeFilterEquation
import io.lumeer.datafilters.model.AttributeLock
import io.lumeer.datafilters.model.AttributeLockExceptionGroup
import io.lumeer.datafilters.model.Collection
import io.lumeer.datafilters.model.CollectionAttributeFilter
import io.lumeer.datafilters.model.ConditionType
import io.lumeer.datafilters.model.ConditionValue
import io.lumeer.datafilters.model.ConstraintData
import io.lumeer.datafilters.model.CurrencyData
import io.lumeer.datafilters.model.DocumentModel
import io.lumeer.datafilters.model.EquationOperator
import io.lumeer.datafilters.model.LinkAttributeFilter
import io.lumeer.datafilters.model.LinkInstanceModel
import io.lumeer.datafilters.model.LinkType
import io.lumeer.datafilters.model.Query
import io.lumeer.datafilters.model.QueryStem
import io.lumeer.datafilters.model.SelectOption
import io.lumeer.datafilters.model.SelectionList
import io.lumeer.datafilters.model.Team
import io.lumeer.datafilters.model.User
import io.lumeer.datafilters.model.View

/** The models of the parity tests from the decoded JSON of the vectors (the plain objects the JS library got). */
@Suppress("UNCHECKED_CAST")
internal object ParityModels {

    class MapDocument(override val id: String, override val collectionId: String, private val data: Map<String, Any?>, override val parentId: String?) : DocumentModel {
        override fun value(attributeId: String): Any? = data[attributeId]
    }

    class MapLinkInstance(override val id: String, override val linkTypeId: String, override val documentIds: List<String>, private val data: Map<String, Any?>) : LinkInstanceModel {
        override fun value(attributeId: String): Any? = data[attributeId]
    }

    fun Any?.asMap(): Map<String, Any?> = this as? Map<String, Any?> ?: emptyMap()
    fun Any?.asList(): List<Any?> = this as? List<Any?> ?: emptyList()

    private fun user(value: Any?): User? = value?.asMap()?.let { User(it["id"] as String?, it["name"] as String?, it["email"] as String?) }

    fun constraintData(map: Map<String, Any?>, now: Long): ConstraintData = ConstraintData(
        users = map["users"].asList().mapNotNull { user(it) },
        teams = map["teams"].asList().map { val t = it.asMap(); Team(t["id"] as String?, t["name"] as String?, t["users"].asList().map { u -> u as String }) },
        currentUser = user(map["currentUser"]),
        durationUnitsMap = map["durationUnitsMap"]?.asMap()?.mapValues { it.value as String },
        currencyData = map["currencyData"]?.asMap()?.let { CurrencyData(it["abbreviations"].asList().map { a -> a as String }, it["ordinals"].asList().map { o -> o as String }) },
        selectionLists = map["selectionLists"].asList().map {
            val l = it.asMap()
            SelectionList(l["id"] as String?, l["displayValues"] == true, l["options"].asList().map { o -> SelectOption(o.asMap()["value"], o.asMap()["displayValue"] as String?) })
        },
        timezone = map["timezone"] as String?,
        locale = map["locale"] as String?,
        nowMillis = now,
        views = map["views"].asList().map { val v = it.asMap(); View(v["id"] as String?, v["name"] as String?) },
    )

    private fun conditionValues(list: Any?): List<ConditionValue> = list.asList().map { ConditionValue(it.asMap()["type"] as String?, it.asMap()["value"]) }

    private fun equation(value: Any?): AttributeFilterEquation? = value?.asMap()?.let { e ->
        val filter = e["filter"]?.asMap()
        AttributeFilterEquation(
            e["equations"].asList().mapNotNull { equation(it) },
            filter?.let { AttributeFilter(it["attributeId"] as String, ConditionType.fromValue(it["condition"] as String?), conditionValues(it["conditionValues"])) },
            EquationOperator.fromValue(e["operator"] as String?),
        )
    }

    private fun lock(value: Any?): AttributeLock? = value?.asMap()?.let { l ->
        AttributeLock(l["locked"] == true, l["exceptionGroups"].asList().map { g ->
            val group = g.asMap()
            AttributeLockExceptionGroup(group["type"] as String?, group["typeValue"].asList().map { it as String }, equation(group["equation"]))
        })
    }

    private fun attributes(list: Any?): List<Attribute> = list.asList().map { a ->
        val attribute = a.asMap()
        val constraint = attribute["constraint"]?.asMap()
        Attribute(attribute["id"] as String, constraint?.let { createConstraint(it["type"] as String?, it["config"]?.asMap()) }, lock(attribute["lock"]))
    }

    fun documents(list: Any?): List<MapDocument> = list.asList().map {
        val d = it.asMap()
        MapDocument(d["id"] as String, d["collectionId"] as String, d["data"].asMap(), d["metaData"]?.asMap()?.get("parentId") as String?)
    }

    fun linkInstances(list: Any?): List<MapLinkInstance> = list.asList().map {
        val l = it.asMap()
        MapLinkInstance(l["id"] as String, l["linkTypeId"] as String, l["documentIds"].asList().map { id -> id as String }, l["data"].asMap())
    }

    fun collections(list: Any?): List<Collection> = list.asList().map {
        val c = it.asMap()
        Collection(c["id"] as String, attributes(c["attributes"]))
    }

    fun linkTypes(list: Any?): List<LinkType> = list.asList().map {
        val l = it.asMap()
        LinkType(l["id"] as String, l["collectionIds"].asList().map { id -> id as String }, attributes(l["attributes"]))
    }

    fun query(value: Any?): Query {
        val query = value.asMap()
        val stems = query["stems"].asList().map {
            val s = it.asMap()
            QueryStem(
                collectionId = s["collectionId"] as String,
                linkTypeIds = s["linkTypeIds"].asList().map { id -> id as String },
                documentIds = s["documentIds"].asList().map { id -> id as String }.toSet(),
                filters = s["filters"].asList().map { f ->
                    val filter = f.asMap()
                    CollectionAttributeFilter(filter["collectionId"] as String, filter["attributeId"] as String, ConditionType.fromValue(filter["condition"] as String?), conditionValues(filter["conditionValues"]))
                },
                linkFilters = s["linkFilters"].asList().map { f ->
                    val filter = f.asMap()
                    LinkAttributeFilter(filter["linkTypeId"] as String, filter["attributeId"] as String, ConditionType.fromValue(filter["condition"] as String?), conditionValues(filter["conditionValues"]))
                },
            )
        }
        return Query(stems, query["fulltexts"].asList().map { it as String }, (query["page"] as Number?)?.toInt(), (query["pageSize"] as Number?)?.toInt())
    }
}
