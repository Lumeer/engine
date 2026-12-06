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
package io.lumeer.datafilters.js

import io.lumeer.datafilters.parity.loadRawVectors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The JS API with the plain objects web-ui passes: replays the filterDocumentsAndLinksDataByQuery vectors of 0.8.6
 * (FilterDataVectorsTest) through the exported functions and checks that they return the same instances.
 */
class JsApiTest {

    private fun ids(array: dynamic): List<String> = (array as Array<dynamic>).map { it.id as String }

    private fun json(value: dynamic): String = JSON.stringify(value)

    @Test
    fun replayVectorsThroughTheApi() {
        val root = loadRawVectors("parity.filterDataVectors")
        // the vectors were made with a fixed "now" (relative date conditions); the API reads the clock
        val now = root.now
        val realNow = js("Date.now")
        js("Date.now = function () { return now; }")
        try {
            replay(root)
        } finally {
            js("Date.now = realNow")
        }
    }

    private fun replay(root: dynamic) {
        val failures = mutableListOf<String>()
        var total = 0
        for (dataset in root.datasets as Array<dynamic>) {
            val constraintData = root.constraintData[dataset.constraintData as String]
            for (call in dataset.calls as Array<dynamic>) {
                total++
                val expected = call.expected
                val result = filterDocumentsAndLinksDataByQuery(
                    dataset.documents, dataset.collections, dataset.linkTypes, dataset.linkInstances, call.query,
                    null, null, constraintData, call.includeChildren as Boolean, call.includeNonLinkedDocuments as Boolean,
                )
                val actual = newObject()
                actual.uniqueDocuments = ids(result.uniqueDocuments).toTypedArray()
                actual.uniqueLinkInstances = ids(result.uniqueLinkInstances).toTypedArray()
                actual.dataByStems = (result.dataByStems as Array<dynamic>?)?.map { stem ->
                    val item = newObject()
                    item.collectionId = stem.stem.collectionId
                    item.documents = ids(stem.documents).toTypedArray()
                    item.linkInstances = ids(stem.linkInstances).toTypedArray()
                    item
                }?.toTypedArray()
                if (actual.dataByStems == null) actual.dataByStems = null
                if (json(actual) != json(expected)) {
                    failures.add("query=${json(call.query)}\n  expected=${json(expected)}\n  actual=${json(actual)}")
                }
                val plain = filterDocumentsAndLinksByQuery(
                    dataset.documents, dataset.collections, dataset.linkTypes, dataset.linkInstances, call.query,
                    null, null, constraintData, call.includeChildren as Boolean, call.includeNonLinkedDocuments as Boolean,
                )
                assertEquals(json(result.uniqueDocuments), json(plain.documents))
                assertEquals(json(result.uniqueLinkInstances), json(plain.linkInstances))
            }
        }
        assertTrue(total > 0, "no vectors")
        if (failures.isNotEmpty()) fail("${failures.size} of $total calls differ\n" + failures.take(5).joinToString("\n"))
    }

    @Test
    fun returnsTheSameInstances() {
        val documents = js("[{id: 'd1', collectionId: 'c1', data: {a1: 'abc'}}, {id: 'd2', collectionId: 'c1', data: {a1: 'xyz'}}]")
        val linkInstances = js("[]")
        val collections = js("[{id: 'c1', attributes: [{id: 'a1', constraint: {type: 'Text', config: {}}}]}]")
        val stem = js("({collectionId: 'c1', filters: [{collectionId: 'c1', attributeId: 'a1', condition: 'contains', conditionValues: [{value: 'ab'}]}]})")
        val query = newObject()
        query.stems = arrayOf(stem)
        val result = filterDocumentsAndLinksDataByQuery(documents, collections, js("[]"), linkInstances, query, null, null, null, null, null)
        assertEquals(1, result.uniqueDocuments.length)
        assertSame(documents[0], result.uniqueDocuments[0])
        assertSame(stem, result.dataByStems[0].stem)

        // an empty query returns the arrays it got
        val empty = filterDocumentsAndLinksByQuery(documents, collections, js("[]"), linkInstances, newObject(), null, null, null, null, null)
        assertSame(documents, empty.documents)
        assertSame(linkInstances, empty.linkInstances)
        assertEquals(undefined, filterDocumentsAndLinksDataByQuery(documents, collections, js("[]"), linkInstances, null, null, null, null, null, null).dataByStems)
    }

    @Test
    fun readsObjectValues() {
        val documents = js("[{id: 'd1', collectionId: 'c1', data: {a1: {street: 'Main', city: 'Brno'}}}, {id: 'd2', collectionId: 'c1', data: {a1: {city: 'Praha'}}}]")
        val collections = js("[{id: 'c1', attributes: [{id: 'a1', constraint: {type: 'Address', config: {fields: ['street', 'city']}}}]}]")
        val query = js("({fulltexts: ['brno']})")
        val result = filterDocumentsAndLinksByQuery(documents, collections, js("[]"), js("[]"), query, null, null, null, null, null)
        assertEquals(listOf("d1"), ids(result.documents))
    }

    private fun newObject(): dynamic = js("({})")
}
