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
@file:OptIn(ExperimentalJsExport::class)

package io.lumeer.datafilters.js

import io.lumeer.datafilters.constraint.Constraint
import io.lumeer.datafilters.constraint.createConstraint
import io.lumeer.datafilters.filter.DocumentsAndLinksData
import io.lumeer.datafilters.filter.filterDocumentsAndLinksDataByQuery as filterDataByQuery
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

/*
 * JS entry points for web-ui (npm package @lumeer/data-filters-kmp): the filter functions of @lumeer/data-filters 0.8.6
 * with the same arguments. They accept the plain objects of the web-ui store (collections and link types with the
 * constraints of 0.8.6 or plain {type, config}) and return the same object instances. Collections, link types,
 * constraints and constraint data are converted once per object (store objects are immutable); documents and link
 * instances are wrapped and their values converted when they are read.
 */

private fun isArray(v: dynamic): Boolean = js("Array.isArray(v)")
private fun objectKeys(o: dynamic): Array<String> = js("Object.keys(o)")
private fun newObject(): dynamic = js("({})")
private fun newWeakMap(): dynamic = js("new WeakMap()")
private fun isObject(v: dynamic): Boolean = v != null && jsTypeOf(v) == "object"
private fun str(v: dynamic): String? = if (v == null) null else if (jsTypeOf(v) == "string") v.unsafeCast<String>() else v.toString()

private fun <T> list(v: dynamic, map: (dynamic) -> T): List<T> {
    if (v == null || !isArray(v)) return emptyList()
    val array = v.unsafeCast<Array<dynamic>>()
    val result = ArrayList<T>(array.size)
    for (item in array) result.add(map(item))
    return result
}

private fun strings(v: dynamic): List<String> = list(v) { str(it) ?: "" }

private fun <T> jsArray(items: List<T>, map: (T) -> dynamic): dynamic {
    val array = js("[]")
    for (item in items) array.push(map(item))
    return array
}

/** A JS value as the filters read it: arrays as lists, plain objects as maps (undefined as null) */
private fun toK(v: dynamic): Any? {
    if (v == null) return null
    val type = jsTypeOf(v)
    if (type == "string" || type == "number" || type == "boolean") return v
    if (isArray(v)) {
        val array = v.unsafeCast<Array<dynamic>>()
        val result = ArrayList<Any?>(array.size)
        for (item in array) result.add(toK(item))
        return result
    }
    if (type == "object") {
        val result = LinkedHashMap<String, Any?>()
        for (key in objectKeys(v)) result[key] = toK(v[key])
        return result
    }
    return v
}

private class JsDocument(val source: dynamic) : DocumentModel {
    override val id: String = str(source.id) ?: "undefined"
    override val collectionId: String = str(source.collectionId) ?: "undefined"
    override val parentId: String? = str(source.metaData?.parentId)
    private val data: dynamic = source.data

    override fun value(attributeId: String): Any? = if (data == null) null else toK(data[attributeId])
}

private class JsLinkInstance(val source: dynamic) : LinkInstanceModel {
    override val id: String = str(source.id) ?: "undefined"
    override val linkTypeId: String = str(source.linkTypeId) ?: "undefined"
    private var ids: List<String>? = null

    // read only for stems with link types
    override val documentIds: List<String>
        get() = ids ?: list(source.documentIds) { str(it) ?: "undefined" }.also { ids = it }
    private val data: dynamic = source.data

    override fun value(attributeId: String): Any? = if (data == null) null else toK(data[attributeId])
}

// ---------- store objects, converted once per instance

private val collectionsCache = newWeakMap()
private val linkTypesCache = newWeakMap()
private val constraintsCache = newWeakMap()
private val constraintDataCache = newWeakMap()

private fun <T : Any> cached(cache: dynamic, key: dynamic, create: () -> T): T {
    if (!isObject(key)) return create()
    val value = cache.get(key)
    if (value != null) return value.unsafeCast<T>()
    return create().also { cache.set(key, it) }
}

private fun toUser(user: dynamic): User? = if (user == null) null else User(str(user.id), str(user.name), str(user.email))

private fun toConstraintData(data: dynamic): ConstraintData? {
    if (!isObject(data)) return null
    return cached(constraintDataCache, data) {
        val unitsMap = data.durationUnitsMap
        ConstraintData(
            users = list(data.users) { toUser(it) }.filterNotNull(),
            teams = list(data.teams) { Team(str(it.id), str(it.name), strings(it.users)) },
            currentUser = toUser(data.currentUser),
            durationUnitsMap = if (!isObject(unitsMap)) null else objectKeys(unitsMap).associateWith { str(unitsMap[it]) ?: "" },
            currencyData = if (!isObject(data.currencyData)) null else CurrencyData(strings(data.currencyData.abbreviations), strings(data.currencyData.ordinals)),
            selectionLists = list(data.selectionLists) { l ->
                SelectionList(str(l.id), l.displayValues == true, list(l.options) { SelectOption(toK(it.value), str(it.displayValue)) })
            },
            timezone = str(data.timezone),
            locale = str(data.locale),
            views = list(data.views) { View(str(it.id), str(it.name)) },
        )
    }
}

@Suppress("UNCHECKED_CAST")
private fun toConstraint(constraint: dynamic): Constraint? {
    if (!isObject(constraint)) return null
    return cached(constraintsCache, constraint) {
        createConstraint(str(constraint.type), toK(constraint.config) as? Map<String, Any?>)
    }
}

private fun toConditionValues(values: dynamic): List<ConditionValue> = list(values) { ConditionValue(str(it.type), toK(it.value)) }

private fun toEquation(equation: dynamic): AttributeFilterEquation? {
    if (equation == null) return null
    val filter = equation.filter
    return AttributeFilterEquation(
        equations = list(equation.equations) { toEquation(it) }.filterNotNull(),
        filter = if (filter == null) null else AttributeFilter(str(filter.attributeId) ?: "", ConditionType.fromValue(str(filter.condition)), toConditionValues(filter.conditionValues)),
        operator = EquationOperator.fromValue(str(equation.operator)),
    )
}

private fun toLock(lock: dynamic): AttributeLock? = if (lock == null) null else AttributeLock(
    locked = lock.locked == true,
    exceptionGroups = list(lock.exceptionGroups) { AttributeLockExceptionGroup(str(it.type), strings(it.typeValue), toEquation(it.equation)) },
)

private fun toAttributes(attributes: dynamic): List<Attribute> =
    list(attributes) { Attribute(str(it.id) ?: "", toConstraint(it.constraint), toLock(it.lock)) }

private fun toCollection(collection: dynamic): Collection? {
    if (!isObject(collection)) return null
    return cached(collectionsCache, collection) { Collection(str(collection.id) ?: "", toAttributes(collection.attributes)) }
}

private fun toLinkType(linkType: dynamic): LinkType? {
    if (!isObject(linkType)) return null
    return cached(linkTypesCache, linkType) { LinkType(str(linkType.id) ?: "", strings(linkType.collectionIds), toAttributes(linkType.attributes)) }
}

private fun toQuery(query: dynamic): Query? {
    if (!isObject(query)) return null
    val stems = list(query.stems) { stem ->
        QueryStem(
            collectionId = str(stem.collectionId) ?: "",
            linkTypeIds = strings(stem.linkTypeIds),
            documentIds = strings(stem.documentIds).toSet(),
            filters = list(stem.filters) {
                CollectionAttributeFilter(str(it.collectionId) ?: "", str(it.attributeId) ?: "", ConditionType.fromValue(str(it.condition)), toConditionValues(it.conditionValues))
            },
            linkFilters = list(stem.linkFilters) {
                LinkAttributeFilter(str(it.linkTypeId) ?: "", str(it.attributeId) ?: "", ConditionType.fromValue(str(it.condition)), toConditionValues(it.conditionValues))
            },
        )
    }
    return Query(stems, strings(query.fulltexts), (query.page as? Number)?.toInt(), (query.pageSize as? Number)?.toInt())
}

// ---------- the functions of 0.8.6

/** queryIsEmptyExceptPagination of 0.8.6 */
private fun isEmptyExceptPagination(query: dynamic): Boolean =
    !((isArray(query.stems) && (query.stems.length as Int) > 0) || (isArray(query.fulltexts) && (query.fulltexts.length as Int) > 0))

/** paginate of 0.8.6: the same array without pagination */
private fun paginate(documents: dynamic, query: dynamic): dynamic {
    val page = query?.page as? Number
    val pageSize = query?.pageSize as? Number
    if (page == null || pageSize == null || (page.toInt() == 0 && pageSize.toInt() == 0) || documents == null) return documents
    return documents.slice(page.toInt() * pageSize.toInt(), (page.toInt() + 1) * pageSize.toInt())
}

/** The filtered data, or null when the query is empty except pagination (nothing is filtered then). */
private fun filter(
    documents: dynamic, collections: dynamic, linkTypes: dynamic, linkInstances: dynamic, query: dynamic, constraintData: dynamic,
    includeChildren: Boolean?, includeNonLinkedDocuments: Boolean?,
): DocumentsAndLinksData<JsDocument, JsLinkInstance>? = if (!isObject(query) || isEmptyExceptPagination(query)) null else filterDataByQuery(
    documents = list(documents) { JsDocument(it) },
    collections = list(collections) { toCollection(it) }.filterNotNull(),
    linkTypes = list(linkTypes) { toLinkType(it) }.filterNotNull(),
    linkInstances = list(linkInstances) { JsLinkInstance(it) },
    query = toQuery(query),
    constraintData = toConstraintData(constraintData),
    includeChildren = includeChildren == true,
    includeNonLinkedDocuments = includeNonLinkedDocuments == true,
)

/**
 * filterDocumentsAndLinksByQuery of @lumeer/data-filters 0.8.6: {documents, linkInstances} that meet the query.
 * The permissions are not used (neither by 0.8.6).
 */
@JsExport
fun filterDocumentsAndLinksByQuery(
    documents: dynamic,
    collections: dynamic,
    linkTypes: dynamic,
    linkInstances: dynamic,
    query: dynamic,
    collectionsPermissions: dynamic,
    linkTypePermissions: dynamic,
    constraintData: dynamic,
    includeChildren: Boolean?,
    includeNonLinkedDocuments: Boolean?,
): dynamic {
    val output = newObject()
    val result = filter(documents, collections, linkTypes, linkInstances, query, constraintData, includeChildren, includeNonLinkedDocuments)
    if (result == null) {
        output.documents = paginate(documents, query)
        output.linkInstances = linkInstances
        return output
    }
    output.documents = jsArray(result.uniqueDocuments) { it.source }
    output.linkInstances = jsArray(result.uniqueLinkInstances) { it.source }
    return output
}

/**
 * filterDocumentsAndLinksDataByQuery of @lumeer/data-filters 0.8.6: {uniqueDocuments, uniqueLinkInstances, dataByStems}.
 * dataByStems has the stems of the query (one per collection for a query without stems); it is missing when the query has
 * no stems and no fulltexts. The permissions are not used (neither by 0.8.6).
 */
@JsExport
fun filterDocumentsAndLinksDataByQuery(
    documents: dynamic,
    collections: dynamic,
    linkTypes: dynamic,
    linkInstances: dynamic,
    query: dynamic,
    collectionsPermissions: dynamic,
    linkTypePermissions: dynamic,
    constraintData: dynamic,
    includeChildren: Boolean?,
    includeNonLinkedDocuments: Boolean?,
): dynamic {
    val output = newObject()
    val result = filter(documents, collections, linkTypes, linkInstances, query, constraintData, includeChildren, includeNonLinkedDocuments)
    if (result == null) {
        output.uniqueDocuments = paginate(documents, query)
        output.uniqueLinkInstances = linkInstances
        return output
    }
    output.uniqueDocuments = jsArray(result.uniqueDocuments) { it.source }
    output.uniqueLinkInstances = jsArray(result.uniqueLinkInstances) { it.source }
    val stems = query.stems
    val hasStems = isArray(stems) && (stems.length as Int) > 0
    output.dataByStems = jsArray(result.dataByStems.orEmpty().withIndex().toList()) { (index, stemData) ->
        val item = newObject()
        if (hasStems) {
            item.stem = stems[index]
        } else {
            val stem = newObject()
            stem.collectionId = stemData.stem.collectionId
            item.stem = stem
        }
        item.documents = jsArray(stemData.documents) { it.source }
        item.linkInstances = jsArray(stemData.linkInstances) { it.source }
        item
    }
    return output
}
