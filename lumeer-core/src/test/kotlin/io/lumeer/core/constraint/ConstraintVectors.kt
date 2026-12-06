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
package io.lumeer.core.constraint

import com.fasterxml.jackson.databind.ObjectMapper
import com.mongodb.client.model.geojson.NamedCoordinateReferenceSystem
import com.mongodb.client.model.geojson.Point
import com.mongodb.client.model.geojson.Position
import io.lumeer.api.model.Attribute
import io.lumeer.api.model.Collection
import io.lumeer.api.model.CollectionAttributeFilter
import io.lumeer.api.model.CollectionPurpose
import io.lumeer.api.model.CollectionPurposeType
import io.lumeer.api.model.ConditionType
import io.lumeer.api.model.ConditionValue
import io.lumeer.api.model.Constraint
import io.lumeer.api.model.ConstraintType
import io.lumeer.api.model.LinkAttributeFilter
import io.lumeer.api.model.LinkType
import io.lumeer.api.model.Query
import io.lumeer.api.model.QueryStem
import io.lumeer.core.util.CollectionPurposeUtils
import io.lumeer.engine.api.data.DataDocument
import java.io.File
import java.io.InputStream
import java.math.BigDecimal
import java.util.Date
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Vectors of the storage conversions of constraint values: ConstraintManager encode / encodeForFce / decode /
 * encodeQuery / decodeQuery / encodeDataTypes..., the attribute type converters (ConstraintConverterFactory) and the
 * done state of task collections, over a generated input set. They were recorded from the Java implementation before
 * the logic moved to data-filters (io.lumeer.datafilters.storage) and are replayed by [ConstraintVectorsTest].
 *
 * Values keep their Java types: a value is null or a one-key object, {"s": string}, {"b": boolean}, {"l": long},
 * {"i": int}, {"d": double (Double.toString)}, {"bd": BigDecimal.toString()}, {"date": epoch millis}, {"pt": [x, y],
 * "crs": name}, {"doc": [[key, value]...]} (DataDocument), {"map": [[key, value]...]}, {"list": [...]}; a call that
 * throws is {"err": exception class}.
 */
object ConstraintVectors {

    /** generator time zone; the date converters use the server zone */
    const val ZONE = "Europe/Prague"

    private val mapper = ObjectMapper()

    fun enc(value: Any?): Any? = when (value) {
        null -> null
        is String -> mapOf("s" to value)
        is Boolean -> mapOf("b" to value)
        is Long -> mapOf("l" to value.toString())
        is Int -> mapOf("i" to value)
        is Double -> mapOf("d" to value.toString())
        is BigDecimal -> mapOf("bd" to value.toString())
        is Date -> mapOf("date" to value.time.toString())
        is Point -> mapOf("pt" to value.coordinates.values.map { it.toString() }, "crs" to (value.coordinateReferenceSystem as? NamedCoordinateReferenceSystem)?.name)
        is DataDocument -> mapOf("doc" to value.entries.map { listOf(it.key, enc(it.value)) })
        is Map<*, *> -> mapOf("map" to value.entries.map { listOf(it.key.toString(), enc(it.value)) })
        is List<*> -> mapOf("list" to value.map { enc(it) })
        else -> mapOf("other" to value.javaClass.name, "str" to value.toString())
    }

    @Suppress("UNCHECKED_CAST")
    fun dec(json: Any?): Any? {
        if (json == null) return null
        val map = json as Map<String, Any?>
        val (key, v) = map.entries.first()
        return when (key) {
            "s" -> v as String
            "b" -> v as Boolean
            "l" -> (v as String).toLong()
            "i" -> (v as Number).toInt()
            "d" -> (v as String).toDouble()
            "bd" -> BigDecimal(v as String)
            "date" -> Date((v as String).toLong())
            "pt" -> {
                val position = Position((v as List<String>).map { it.toDouble() })
                val crs = map["crs"] as String?
                if (crs != null) Point(NamedCoordinateReferenceSystem.EPSG_4326, position) else Point(position)
            }
            "doc" -> DataDocument().also { doc -> (v as List<List<Any?>>).forEach { doc[it[0] as String] = dec(it[1]) } }
            "map" -> LinkedHashMap<String, Any?>().also { m -> (v as List<List<Any?>>).forEach { m[it[0] as String] = dec(it[1]) } }
            "list" -> (v as List<Any?>).map { dec(it) }.toMutableList()
            else -> throw IllegalArgumentException("unknown tag $key")
        }
    }

    /** the result of a call: the encoded value, or {"err": class} */
    fun result(call: () -> Any?): Any? = try {
        enc(call())
    } catch (e: Throwable) {
        mapOf("err" to e.javaClass.simpleName)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Execution of a case (the same code records and replays)

    private fun constraint(type: String?, config: Any?): Constraint? = when (type) {
        null -> null
        "" -> Constraint(null, config)
        else -> Constraint(ConstraintType.valueOf(type), config)
    }

    private fun manager(locale: String): ConstraintManager = ConstraintManager().apply { setLocale(Locale.forLanguageTag(locale)) }

    private val managers = HashMap<String, ConstraintManager>()

    private fun <T> withDefaultLocale(tag: String?, call: () -> T): T {
        val original = Locale.getDefault()
        if (tag != null) Locale.setDefault(Locale.forLanguageTag(tag))
        try {
            return call()
        } finally {
            Locale.setDefault(original)
        }
    }

    private fun attribute(id: String, type: String?, config: Any?) = Attribute(id, id, null, constraint(type, config), null, null, null, 0, null)

    @Suppress("UNCHECKED_CAST")
    fun run(case: Map<String, Any?>): Any? {
        val kind = case["kind"] as String
        val locale = case["locale"] as String? ?: "en_US"
        val cm = managers.getOrPut(locale) { manager(locale) }
        val value = { dec(case["value"]) }
        val cons = { constraint(case["type"] as String?, dec(case["config"])) }
        return withDefaultLocale(case["defaultLocale"] as String?) {
            when (kind) {
                "isNumber" -> result { cm.isNumber(dec(case["value"]) as String) }
                "encodePlain" -> result { cm.encode(value()) }
                "encode" -> result { cm.encode(value(), cons()) }
                "encodeForFce" -> result { cm.encodeForFce(value(), cons()) }
                "decode" -> result { cm.decode(value(), cons()) }
                "data" -> runData(cm, case)
                "query" -> runQuery(cm, case)
                "convert" -> runConvert(cm, case)
                "done" -> result {
                    val stateAttribute = attribute("a1", case["type"] as String?, null)
                    val collection = Collection("C", "c", "", "", null)
                    collection.id = "c1"
                    collection.attributes = setOf(stateAttribute)
                    collection.purpose = CollectionPurpose(CollectionPurposeType.Tasks, DataDocument().append(CollectionPurpose.META_STATE_ATTRIBUTE_ID, "a1")
                        .append(CollectionPurpose.META_FINAL_STATES_LIST, dec(case["finalStates"])))
                    CollectionPurposeUtils.isDoneState(dec(case["data"]) as DataDocument?, collection)
                }
                else -> throw IllegalArgumentException(kind)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun attributes(case: Map<String, Any?>): List<Attribute> =
        (case["attributes"] as List<List<Any?>>).mapIndexed { i, (type, config) -> attribute("a${i + 1}", type as String?, dec(config)) }

    private fun runData(cm: ConstraintManager, case: Map<String, Any?>): Any? {
        val attributes = attributes(case)
        val data = dec(case["value"]) as DataDocument?
        val collection = Collection("C", "c", "", "", null).also { it.id = "c1"; it.attributes = attributes.toSet() }
        val linkType = LinkType("l", listOf("c1", "c2"), attributes, null, null, null).also { it.id = "l1" }
        return listOf(
            result { cm.encodeDataTypes(collection, data) },
            result { cm.encodeDataTypesForFce(collection, data) },
            result { cm.decodeDataTypes(collection, data) },
            result { cm.encodeDataTypes(linkType, data) },
            result { cm.encodeDataTypesForFce(linkType, data) },
            result { cm.decodeDataTypes(linkType, data) },
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun runQuery(cm: ConstraintManager, case: Map<String, Any?>): Any? {
        val attributes = attributes(case)
        val collection = Collection("C", "c", "", "", null).also { it.id = "c1"; it.attributes = attributes.toSet() }
        val linkType = LinkType("l", listOf("c1", "c2"), attributes, null, null, null).also { it.id = "l1" }
        val values = (dec(case["value"]) as List<Any?>)
        fun query(): Query {
            val filters = attributes.mapIndexed { i, a -> CollectionAttributeFilter("c1", a.id, ConditionType.EQUALS, listOf(ConditionValue(values[i % values.size]), ConditionValue("type", null))) } +
                CollectionAttributeFilter("cX", "a1", ConditionType.EQUALS, listOf(ConditionValue(values[0])))
            val linkFilters = attributes.mapIndexed { i, a -> LinkAttributeFilter("l1", a.id, ConditionType.NOT_EQUALS, listOf(ConditionValue(values[(i + 1) % values.size]))) }
            return Query(listOf(QueryStem(null, "c1", listOf("l1"), null, filters, linkFilters)), setOf("x"), 1, 2)
        }
        fun summary(q: Query): Any? = q.stems.flatMap { stem ->
            stem.filters.map { f -> f.conditionValues.map { listOf(it.type, enc(it.value)) } } + stem.linkFilters.map { f -> f.conditionValues.map { listOf(it.type, enc(it.value)) } }
        }
        fun attempt(call: () -> Query): Any? = try { summary(call()) } catch (e: Throwable) { mapOf("err" to e.javaClass.simpleName) }
        return listOf(
            attempt { cm.encodeQuery(query(), listOf(collection), listOf(linkType)) },
            attempt { cm.decodeQuery(query(), listOf(collection), listOf(linkType)) },
            attempt { cm.encodeQuery(query(), mapOf("c1" to collection), mapOf("l1" to linkType)) },
            attempt { cm.decodeQuery(query(), mapOf("c1" to collection), mapOf("l1" to linkType)) },
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun runConvert(cm: ConstraintManager, case: Map<String, Any?>): Any? {
        val from = attribute(case["fromId"] as String, case["fromType"] as String?, dec(case["fromConfig"]))
        val to = attribute(case["toId"] as String, case["toType"] as String?, dec(case["toConfig"]))
        val factory = ConstraintConverterFactory(cm, case["userLocale"] as String?)
        val converter = try {
            factory.getConstraintConverter(from, to) ?: return mapOf("none" to true)
        } catch (e: Throwable) {
            return mapOf("initErr" to e.javaClass.simpleName)
        }
        val documents = if (case["fromId"] == case["toId"]) convertDocuments else listOf(DataDocument("a1", "yes").append("a2", "x"), DataDocument("a1", "yes"), DataDocument("a2", "yes"))
        return documents.map { doc -> result { converter.getPatchDocument(DataDocument(doc)) } }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Inputs

    private val types = ConstraintType.entries.map { it.name }

    private val numberStrings = listOf(
        "0", "1", "-1", "+1", "00", "007", "0.5", "-0.5", "0,5", "00.5", "0.", ".5", "-.5", "5.", "-0", "+0", "-0.0", "0.0", "0E5", "0e0",
        "12", "123456789", "-123456789", "2.34", "2,34", "2,34e3", "-2.34e-3", "1e5", "1E5", "1e+5", "1E+5", "1e-5", "1.5e10", "1,5E-10",
        "1.50", "1.500", "10", "100", "1000", "1e0", "1E0", "1.0", "1.000", "2.0e3", "12.30e-1",
        "9223372036854775807", "9223372036854775808", "-9223372036854775808", "-9223372036854775809", "18446744073709551616",
        "12345678901234567890123456789012", "1234567890123456789012345678901234", "12345678901234567890123456789012345",
        "1234567890123456789012345678901234567890", "1.234567890123456789012345678901234", "1.2345678901234567890123456789012345",
        "0.1234567890123456789012345678901234", "0.12345678901234567890123456789012345", "1e6111", "1e6112", "1e6144", "1e6145", "1e6146",
        "12e6143", "123e6143", "1e-6176", "1e-6177", "10e-6177", "1e-6200", "1e308", "1e309", "1.7976931348623157e308", "1.8e308", "-1e309",
        "4.9e-324", "1e-324", "1e-400", "1e400", "1e7000", "-1e7000", "1e-7000", "1e2147483647", "1e2147483648", "1e-2147483648", "1e99999999999",
        "1.5.5", "1,5,5", "1 000", "1,000", "1.000,5", "1_000", "١٢", "0x1A", "1d", "1f", "1L", "NaN", "Infinity", "-Infinity", "∞",
        " 12", "12 ", " 12 ", "\t12", "12\n", "1 2", "- 1", "--1", "+-1", "e5", "1e", "1e+", "1ee5", "1.e5", "1,e5", ".e5", "", " ", "abc", "12abc", "a2",
        "2019-01-20", "1/2", "1%", "50 %", "3.14159265358979323846264338327950288419716939937510", "0.000000000000000000001", "1" + "0".repeat(400),
        "9".repeat(20), "9".repeat(35), "1" + "0".repeat(34), "1" + "0".repeat(33) + "1", "0." + "0".repeat(40) + "1", "1." + "0".repeat(40),
        "0." + "0".repeat(6180) + "1", "1" + "0".repeat(6180), "1." + "0".repeat(6200), "123456789012345678901234567890123456" + "0".repeat(6200),
    )

    private val percentStrings = listOf(
        "50%", "50 %", " 5 0 % ", "%", "50%%", "%50", "1e2%", "0.5%", "-3%", "05%", "abc%", "1,5%", "100%", "12.345%", "0%", "-0%", "1e-3%",
        "9223372036854775807%", "99999999999999999999%", "1e400%", "1e7000%", "1.5e10%", "2,34e3%", "+5%", "5 0%", "50\t%", "50%\n", " 50%", "1.0%", "1.50%",
    )

    private val booleanStrings = listOf("true", "TRUE", "True", " true ", "false", "FALSE", " False", "yes", "ano", "1", "0", "t", "f", "truee", "")

    private val dateStrings = listOf(
        "2020-01-02T03:04:05.678+0000", "2020-01-02T03:04:05.678+0100", "2020-01-02T03:04:05.678-0530", "2020-01-02T03:04:05.678+01:00",
        "2020-01-02T03:04:05.678+01", "2020-01-02T03:04:05.678Z", "2020-01-02T03:04:05.678z", "2020-01-02T03:04:05.678GMT", "2020-01-02T03:04:05.678GMT+1",
        "2020-01-02T03:04:05.678GMT+01:00", "2020-01-02T03:04:05.678GMT+1:30", "2020-01-02T03:04:05.678GMT-05:00", "2020-01-02T03:04:05.678GMT+01",
        "2020-01-02T03:04:05.678GMT+0100", "2020-01-02T03:04:05.678GMT+14", "2020-01-02T03:04:05.678GMT+18", "2020-01-02T03:04:05.678GMT+19",
        "2020-01-02T03:04:05.678GMT+1:30:15", "2020-01-02T03:04:05.678GMT+01:30:15", "2020-01-02T03:04:05.678GMT+013015", "2020-01-02T03:04:05.678GMT+1:3",
        "2020-01-02T03:04:05.678UTC", "2020-01-02T03:04:05.678UT", "2020-01-02T03:04:05.678+1", "2020-01-02T03:04:05.678+010", "2020-01-02T03:04:05.678+01300",
        "2020-01-02T03:04:05.678+013000", "2020-01-02T03:04:05.678+01:30:00", "2020-01-02T03:04:05.678+1800", "2020-01-02T03:04:05.678+1801", "2020-01-02T03:04:05.678+1900",
        "2020-01-02T03:04:05.678+0160", "2020-01-02T03:04:05.678-0000", "2020-01-02T03:04:05.678-00", "2020-01-02T03:04:05.678-00:00", "2020-01-02T03:04:05.678 +0000",
        "2020-01-02T03:04:05.678+01:3", "2020-01-02T03:04:05.678+01:", "2020-01-02T03:04:05.678+", "2020-01-02T03:04:05.678GMT+", "2020-01-02T03:04:05.678gmt",
        "2020-01-02T03:04:05Z", "2020-01-02T03:04:05.6Z", "2020-01-02T03:04:05.67Z", "2020-01-02T03:04:05.6789Z", "2020-01-02T03:04:05.678912Z",
        "2020-01-02T03:04:05.678912345Z", "2020-01-02 03:04:05.678Z", "2020-01-02t03:04:05.678Z", "2020-01-02", "2020-01-02T03:04Z", "2020-01-02T03:04:05.678",
        " 2020-01-02T03:04:05.678Z", "2020-01-02T03:04:05.678Z ", "2020-02-29T00:00:00.000Z", "2021-02-29T00:00:00.000Z", "2021-02-30T00:00:00.000Z",
        "2021-02-31T00:00:00.000Z", "2021-04-31T00:00:00.000Z", "2021-02-32T00:00:00.000Z", "2021-13-01T00:00:00.000Z", "2021-00-01T00:00:00.000Z",
        "2021-01-00T00:00:00.000Z", "2021-01-01T24:00:00.000Z", "2021-01-01T23:60:00.000Z", "2021-01-01T23:59:60.000Z", "2021-1-01T00:00:00.000Z",
        "2021-01-1T00:00:00.000Z", "2021-01-01T1:00:00.000Z", "0000-01-01T00:00:00.000Z", "0001-01-01T00:00:00.000Z", "-0001-01-01T00:00:00.000Z",
        "+2020-01-01T00:00:00.000Z", "10000-01-01T00:00:00.000Z", "+10000-01-01T00:00:00.000Z", "-10000-01-01T00:00:00.000Z", "+999999999-12-31T23:59:59.999Z",
        "+1000000000-01-01T00:00:00.000Z", "+292278994-08-17T07:12:55.807Z", "+292278994-08-17T07:12:55.808Z", "+292278995-01-01T00:00:00.000Z",
        "-292275055-05-16T16:47:04.192Z", "-292275056-01-01T00:00:00.000Z", "1970-01-01T00:00:00.000Z", "1969-12-31T23:59:59.999Z", "999-01-01T00:00:00.000Z",
        "02020-01-01T00:00:00.000Z", "2020-01-02T03:04:05,678Z", "2020-01-02T03:04:05.678+01:00[Europe/Prague]", "2020-01-02T03:04:05.678Europe/Prague",
        "２０２０-01-02T03:04:05.678Z", "2020-01-02T03:04:05.678+0000x", "abc", "", "1577934245678", "+0000-01-01T00:00:00.000Z", "+00001-01-01T00:00:00.000Z",
        "+12345678901234567890-01-01T00:00:00.000Z", "12345678901234567890-01-01T00:00:00.000Z",
    )

    private val coordinateStrings = listOf(
        "49.5, 16.6", "49.5,16.6", "49,5;16,6", "49.5;16.6", "49.5 16.6", "49.5/16.6", "-49.5, -16.6", "16.6, 49.5", "100, 50", "50, 100", "100, 100",
        "91, 181", "-91, 10", "0,0", "0, 0", "0.0, 0.0", "90, 180", "-90, -180", "90.000001, 0", "49.1234567, 16.1", "49.123456, 16.123456", "49.12345678, 16.1",
        "49,123456, 16,5", "49,5, 16,5", "49.5, 16.6, 1", "49.5 , 16.6", " 49.5, 16.6", "49.5, 16.6 ", "49.5,, 16.6", "1.2.3,4", "1.234,5;16", "1.234.567;16",
        "N49°30'0\" E16°36'0\"", "49°30'0\"N 16°36'0\"E", "49°30'0\"N, 16°36'0\"E", "49°30'N 16°36'E", "49°30'0\"S 16°36'0\"W", "16°36'0\"E 49°30'0\"N",
        "49d 30m 0s N 16d 36m 0s E", "49d30m0sN16d36m0sE", "49 30 0 N 16 36 0 E", "49°30.5'N 16°36.25'E", "49°30'15.5\"N 16°36'1,25\"E", "49º30'N 16º36'E",
        "49g30'N 16g36'E", "49o30'N 16o36'E", "49°30′N 16°36′E", "49°30´N 16°36´E", "49°30’N 16°36’E", "49°30'15″N 16°36'1″E", "49°30'15''N 16°36'1''E",
        "49°N 16°E", "49°30'N 16°36'O", "49°30'N 16°36'W", "49°30'n 16°36'e", "49°30'N;16°36'E", "49°30'N/16°36'E", "49°30'N,16°36'E", "49°30'N 16°36'N",
        "49°30'E 16°36'E", "99°30'N 16°36'E", "49°70'N 16°36'E", "N49.5 E16.6", "N 49.5, E 16.6", "49.5N, 16.6E", "49.5N 16.6E", "N49°30.5' E16°36.25'",
        "49 30 N, 16 36 E", "S49.5, W16.6", "49.5S, 16.6W", "49.5S;16.6W", "49°30'0\"N, 16.6", "49.5, 16°36'E", "1d, 2d", "1f, 2", "0x10, 5", "NaN, 5", "Infinity, 5",
        "1e1, 5", "1E-3, 5", "+49.5, +16.6", "49.5000000, 16.6", "49.5, 16.60000001", "4,5", "49", "", "abc", "a, b", "12345", "1, 2", "1 2", "1;2", "1/2",
        "49.5\t16.6", "49.5\n16.6", "-0, -0", "-0.0, 5", "180, 90", "180.1, 89", "-180, 90", "1.0000005, 2", "0.0000005, 0", "0.0000015, 0.0000025",
        "45.0000015, 45.0000025", "12.3456785, 1", "49,5,16,6", "49.5,16.6,", ",49.5,16.6", "49.5 ,16.6", "49.5 ; 16.6", " 49.5 16.6 ",
        "N49.5, E16.6", "N49,5; E16,6", "S 49.5; W 16.6", "49.5 N; 16.6 E", "N 49°30'; E 16°36'", "n49.5;e16.6", "N1.234,5;E16", "N 4 9;E16", "N49.5d;E16.6d",
        "N49 30;E16 36", "N49 30 15;E16 36 1", "N49°30'15.5\";E16°36'1.25\"", "N 49° 30' 15.5'';E 16° 36' 1.25''", "N49.5º;E16.6º", "N49.5o;E16.6o", "N49.5g;E16.6g",
        "N123;E16", "N1234;E16", "N12345;E16", "N 9;E16", "N49.5;W16.6", "N49.5;O16.6", "E49.5;N16.6", "S49.5;S16.6", "49.5N;16.6W", "N-49.5;E16.6",
        "N49.5 ;E16.6", "N4,5;E1,6", "N4.5e1;E16", "Nabc;E16", "N;E", "N49°61';E16", "N49°30'61\";E16", "N49°7'5\";E16°3'", "N49°07'05\";E016°03'",
    )

    private val colorStrings = listOf("red", "Red", "RED", " red", "rebeccapurple", "#ff0000", "#f00", "rgb(255,0,0)", "hsl(0,100%,50%)", "nocolor", "aqua", "cyan", "grey", "gray")

    private val durationStrings = listOf(
        "1w2d3h4m5s", "1w", "2d", "3h", "4m", "5s", "1w2d", "3d 4h", "2h30m", "30m2h", "1w1w", "10h", "100s", "1.5h", "1,5h", "-1h", "h", "1", "5", "-5", "0", "1.5",
        "abc", "", "1t2d", "1t", "1h2n3p4ó5m", "2ó", "1週2日3時4分5秒", "3時", "1W2D", "99999999999999999999h", "9223372036854775807s", "922337203685477w",
        "1w 2d 3h 4m 5s", "1 w", "1d1d1d", "0d", "007h", "1e3s", "1w2d3h4m5sx", "1x", "12:30", "PT1H",
    )

    private val selectValueStrings = listOf("5", "05", "-5", "+5", "5.0", "5,0", "1e3", "-0", "0", " 5", "5 ", "1,000", "1 000", "9223372036854775807",
        "9223372036854775808", "-9223372036854775808", "99999999999999999999", "abc", "a", "Alpha", "", "1.5", "12345678901234567890", "٥", "0x5", "5L", "1_0",
        "1.000", "1 000", "1’000", "−5", "5-", "(5)")

    private val dateFormatStrings = listOf("12.03.2024", "12.3.2024", "2024-03-12", "2024-03-12 10:30", "March 12, 2024 10:30 am", "12 March 2024", "březen 2024",
        "12. března 2024", "31.02.2024", "abc", "", "5", "1710236400000", "2024-03-12T10:30:00.000Z", "12/03/2024", "10:30", "2024", "Mar 12, 2024 10:30 PM")

    private val userStrings = listOf("user@x.com", "a@b.cz, c@d.cz", "a@b.cz,c@d.cz", " a , b ,", ",", ",,", "a,,b", "a, , b", "", "x")

    private val selectDisplayStrings = listOf("Alpha", "Beta", "Alpha, Beta", "Alpha,Beta", " Alpha , Beta ,", "a", "a, b", "One", "One, 1", "c", "d", "Gamma",
        "alpha", "", ",", "a,,b", "1", "x, Alpha, y", "Alpha,\tBeta ")

    private fun nonStringValues(): List<Any?> = listOf(
        null, 0L, 5L, -5L, Long.MAX_VALUE, Long.MIN_VALUE, 3600000L, 5, -5, 0, 1.5, -1.5, 0.0, -0.0, 5.0, 1e300, 1e-300, Double.NaN, Double.POSITIVE_INFINITY,
        Double.NEGATIVE_INFINITY, 123456789.123, BigDecimal("1.50"), BigDecimal("1E+3"), BigDecimal("-0.00"), BigDecimal("12.5"), BigDecimal("123456789012345678901234567890"),
        BigDecimal("1E-400"), true, false, Date(0), Date(1710236400000), Date(-1), Date(253402300800000), Date(-62135596800001),
        Point(NamedCoordinateReferenceSystem.EPSG_4326, Position(49.5, 16.6)), Point(Position(1.0, 2.0)),
        DataDocument("type", "Point").append("coordinates", arrayListOf(1.5, 2.5)), DataDocument("a", 1L),
        mutableListOf("a", "b"), mutableListOf<Any?>(1L, "b"), mutableListOf<Any?>(), mutableListOf<Any?>("Alpha", 1L, true), mutableListOf<Any?>(null),
    )

    private fun randomNumberString(random: Random): String {
        val sb = StringBuilder()
        when (random.nextInt(10)) {
            0 -> sb.append('-')
            1 -> sb.append('+')
            2 -> sb.append(' ')
        }
        val intDigits = 1 + random.nextInt(if (random.nextInt(5) == 0) 45 else 12)
        repeat(intDigits) { sb.append(if (it == 0 && random.nextInt(3) > 0) ('1' + random.nextInt(9)) else ('0' + random.nextInt(10))) }
        if (random.nextInt(2) == 0) {
            sb.append(if (random.nextInt(4) == 0) ',' else '.')
            repeat(1 + random.nextInt(if (random.nextInt(5) == 0) 45 else 8)) { sb.append('0' + random.nextInt(10)) }
        }
        if (random.nextInt(4) == 0) {
            sb.append(if (random.nextBoolean()) 'e' else 'E')
            when (random.nextInt(3)) {
                0 -> sb.append('-')
                1 -> sb.append('+')
            }
            sb.append(random.nextInt(if (random.nextInt(4) == 0) 7000 else 400))
        }
        if (random.nextInt(15) == 0) sb.append(' ')
        if (random.nextInt(10) == 0) sb.append('%')
        return sb.toString()
    }

    private fun randomDate(random: Random): String {
        val year = when (random.nextInt(6)) {
            0 -> random.nextInt(10000).toString().padStart(4, '0')
            else -> (1900 + random.nextInt(200)).toString()
        }
        fun two(max: Int) = random.nextInt(max).toString().padStart(2, '0')
        val offsets = listOf("Z", "+0000", "+0100", "-0230", "+01", "+01:00", "GMT", "GMT+2", "GMT-03:30", "+1345", "-1200", "+14", "GMT+12:45:30", "+013045")
        return "$year-${two(14)}-${two(33)}T${two(25)}:${two(61)}:${two(61)}.${random.nextInt(1000).toString().padStart(3, '0')}${offsets[random.nextInt(offsets.size)]}"
    }

    private fun randomCoordinates(random: Random): String {
        fun coord(max: Int) = (random.nextDouble() * 2 * max - max).let { if (random.nextBoolean()) String.format(Locale.US, "%.${random.nextInt(8)}f", it) else it.toString() }
        val sep = listOf(", ", ",", ";", " ", "/", " ; ")[random.nextInt(6)]
        return if (random.nextInt(4) == 0) {
            val dirs = listOf("N" to "E", "S" to "W", "N" to "W", "S" to "O")[random.nextInt(4)]
            "${random.nextInt(91)}°${random.nextInt(60)}'${random.nextInt(60)}\"${dirs.first}$sep${random.nextInt(181)}°${random.nextInt(60)}'${String.format(Locale.US, "%.2f", random.nextDouble() * 60)}\"${dirs.second}"
        } else "${coord(if (random.nextInt(5) == 0) 200 else 90)}$sep${coord(180)}"
    }

    private fun stringInputs(random: Random): List<String> =
        (numberStrings + percentStrings + booleanStrings + dateStrings + coordinateStrings + colorStrings + selectValueStrings +
            List(400) { randomNumberString(random) } + List(150) { randomDate(random) } + List(150) { randomCoordinates(random) }).distinct()

    private fun case(vararg pairs: Pair<String, Any?>): MutableMap<String, Any?> = linkedMapOf(*pairs)

    fun cases(): List<MutableMap<String, Any?>> {
        val random = Random(20261203)
        val strings = stringInputs(random)
        val values: List<Any?> = strings + nonStringValues()
        val cases = mutableListOf<MutableMap<String, Any?>>()

        // ConstraintManager in several locales (the server locale is en_US)
        for (locale in listOf("en_US", "de", "cs", "sv", "de-CH")) {
            val full = locale == "en_US"
            for (s in strings) {
                cases += case("kind" to "isNumber", "locale" to locale, "value" to enc(s))
                cases += case("kind" to "encodePlain", "locale" to locale, "value" to enc(s))
            }
            val perType = (numberStrings + percentStrings + strings.filter { random.nextInt(4) == 0 }).distinct()
            for (type in listOf(null, "") + types) {
                val typed: List<Any?> = when {
                    full -> values
                    type == "Number" || type == "Percentage" || type == null -> perType
                    else -> emptyList()
                }
                for (v in typed) {
                    cases += case("kind" to "encode", "locale" to locale, "type" to type, "value" to enc(v))
                    if (full) cases += case("kind" to "encodeForFce", "locale" to locale, "type" to type, "value" to enc(v))
                }
            }
        }
        // the Select number check uses the JVM default locale
        for (defaultLocale in listOf("en-US", "de-DE", "cs-CZ", "sv-SE", "de-CH")) {
            for (v in selectValueStrings + numberStrings + nonStringValues()) {
                cases += case("kind" to "encode", "defaultLocale" to defaultLocale, "type" to "Select", "value" to enc(v))
            }
        }

        // decode
        val decodeValues: List<Any?> = values + List(300) {
            when (it % 6) {
                0 -> Date(random.nextLong() % 400_000_000_000_000L)
                1 -> Date((random.nextDouble() * 5_000_000_000_000L).toLong() - 1_000_000_000_000L)
                2 -> BigDecimal(String.format(Locale.US, "%.${random.nextInt(12)}f", (random.nextDouble() - 0.5) * Math.pow(10.0, random.nextInt(30).toDouble()))).scaleByPowerOfTen(random.nextInt(40) - 20)
                3 -> Point(NamedCoordinateReferenceSystem.EPSG_4326, Position(Math.round((random.nextDouble() * 180 - 90) * 1e6) / 1e6, Math.round((random.nextDouble() * 360 - 180) * 1e6) / 1e6))
                4 -> Point(Position(random.nextDouble() * 1e-3, random.nextDouble() * 1e22 * (if (random.nextBoolean()) 1 else -1)))
                else -> DataDocument("type", "Point").append("coordinates", arrayListOf(random.nextDouble() * 100, Math.round(random.nextDouble() * 1e6) / 1e6))
            }
        } + listOf(
            Point(Position(0.1, 1e7)), Point(Position(1e-7, 123456789012.5)), Point(Position(-0.0, 0.0)), Point(Position(Double.MAX_VALUE, Double.MIN_VALUE)),
            Point(Position(1.0E-5, 0.001)), Point(Position(2e-3, 2e23)), Point(Position(9.999999999999999e22, 5e-324)), Point(Position(1.1, 2.2, 3.3)),
            Point(Position(0.3, 100.0 / 3)), Point(Position(1e23, 8.41e21)), Point(Position(2.0e-3, 1.0e-3)), Point(Position(5.0e-5, 123456.7)),
            Point(Position(Double.NaN, Double.POSITIVE_INFINITY)), Point(Position(Double.NEGATIVE_INFINITY, 0.5)),
            DataDocument("type", "Point").append("coordinates", arrayListOf(1L, 2L)),
            DataDocument("type", "Point").append("coordinates", arrayListOf<Any>()), DataDocument("type", "Polygon").append("coordinates", arrayListOf(1.0, 2.0)),
            DataDocument("type", "Point"), DataDocument("type", "Point").append("coordinates", arrayListOf(1.0)),
            DataDocument("type", "Point").append("coordinates", arrayListOf(1e-5, 1e7, 3.0)), DataDocument("type", "point").append("coordinates", arrayListOf(1.0, 2.0)),
            Date(Long.MAX_VALUE), Date(Long.MIN_VALUE), Date(-62167219200000), Date(-62167219200001), Date(253402300799999),
            BigDecimal("0E-10"), BigDecimal("0E+10"), BigDecimal("1E+6111"), BigDecimal("-1.0E-6176"), BigDecimal(java.math.BigInteger.ONE, -50),
        )
        for (type in listOf(null, "") + types) {
            for (v in decodeValues) cases += case("kind" to "decode", "type" to type, "value" to enc(v))
        }

        // documents and queries with all types
        val allTypes: List<String?> = types + listOf<String?>(null, "")
        val documentValues = values.filterIndexed { i, _ -> i % 3 == 0 }
        for (offset in 0 until 40) {
            val doc = DataDocument()
            doc["_id"] = "5f1d"
            allTypes.forEachIndexed { i, _ -> doc["a${i + 1}"] = documentValues[(offset * 7 + i * 13) % documentValues.size] }
            doc["other"] = documentValues[offset % documentValues.size]
            cases += case("kind" to "data", "attributes" to allTypes.map { listOf(it, null) }, "value" to enc(doc))
            cases += case("kind" to "query", "attributes" to allTypes.map { listOf(it, null) },
                "value" to enc(List(allTypes.size + 1) { documentValues[(offset * 11 + it * 5) % documentValues.size] }))
        }
        cases += case("kind" to "data", "attributes" to allTypes.map { listOf(it, null) }, "value" to null)

        cases += convertCases()

        // done state of tasks
        val stateValues = listOf<Any?>(null, true, false, "true", "TRUE", "True", "false", "yes", "Yes", "ano", "áno", "sí", "si", "sim", "да", "是", "はい", "vâng", "כן",
            "1", "0", 1L, 0L, "", "no", "Alpha", mutableListOf("Alpha"), mutableListOf("Beta", "Alpha"), mutableListOf<Any?>())
        for (type in listOf("Boolean", "Select", "Text", null)) {
            for (finalStates in listOf(mutableListOf<Any?>(true), mutableListOf<Any?>(false), mutableListOf<Any?>("ano"), mutableListOf<Any?>("Alpha"), mutableListOf<Any?>(), null, mutableListOf<Any?>("yes", "no"))) {
                for (v in stateValues) {
                    cases += case("kind" to "done", "type" to type, "finalStates" to enc(finalStates), "data" to enc(DataDocument("a1", v)))
                }
            }
            cases += case("kind" to "done", "type" to type, "finalStates" to enc(mutableListOf<Any?>(true)), "data" to null)
            cases += case("kind" to "done", "type" to type, "finalStates" to enc(mutableListOf<Any?>(true)), "data" to enc(DataDocument("a2", true)))
        }
        return cases
    }

    private fun options(vararg options: Pair<Any?, Any?>) = mutableListOf<Any?>(*options.map { (value, display) ->
        LinkedHashMap<String, Any?>().also { it["value"] = value; if (display != Unit) it["displayValue"] = display }
    }.toTypedArray())

    private fun cfg(vararg pairs: Pair<String, Any?>): LinkedHashMap<String, Any?> = linkedMapOf(*pairs)

    private val convertAttributes: List<Pair<String?, Any?>> by lazy {
        val selectOptions = options("a" to "Alpha", "b" to "Beta", 1L to "One", "c" to "", "d" to Unit, "e" to null)
        val otherOptions = options("a" to "Alpha", "x" to "Gamma")
        listOf<Pair<String?, Any?>>(
            null to null, "None" to null, "None" to cfg(), "" to null,
            "Select" to cfg("options" to selectOptions), "Select" to cfg("options" to selectOptions, "multi" to true), "Select" to cfg("options" to otherOptions, "multi" to false),
            "Select" to cfg("options" to selectOptions, "displayValues" to true), "Select" to cfg(), "Select" to null, "Select" to cfg("multi" to true),
            "Color" to cfg(), "Color" to null,
            "Duration" to cfg("type" to "Work"), "Duration" to cfg("type" to "Classic"), "Duration" to cfg("type" to "classic"),
            "Duration" to cfg("type" to "Custom", "conversions" to cfg("w" to 4, "d" to 7, "h" to 30, "m" to 50, "s" to 900)),
            "Duration" to cfg("type" to "Custom", "conversions" to cfg("w" to 4, "d" to 7, "h" to 30, "m" to 50, "s" to 900000000)),
            "Duration" to cfg("type" to "Custom", "conversions" to cfg("w" to 4L, "d" to 7L, "h" to 30L, "m" to 50L, "s" to 900L)),
            "Duration" to cfg("type" to "Other"), "Duration" to cfg(), "Duration" to null,
            "DateTime" to cfg("format" to "DD.MM.YYYY"), "DateTime" to cfg("format" to "YYYY-MM-DD HH:mm", "asUtc" to true),
            "DateTime" to cfg("format" to "MMMM D, YYYY h:mm a", "asUtc" to false), "DateTime" to cfg("format" to "D. MMMM YYYY", "asUtc" to "true"),
            "DateTime" to cfg("format" to ""), "DateTime" to cfg("format" to "LLL", "asUtc" to true), "DateTime" to cfg(), "DateTime" to null,
            "Percentage" to cfg("decimals" to 2), "Percentage" to null, "Boolean" to cfg(), "Boolean" to null, "FileAttachment" to cfg(), "FileAttachment" to null,
            "User" to cfg("multi" to true), "User" to cfg("multi" to false), "User" to cfg(), "User" to null,
            "Number" to cfg(), "Text" to cfg(), "Address" to cfg(), "Coordinates" to cfg(), "Action" to cfg(), "Function" to cfg(), "View" to cfg(), "Link" to cfg(),
            "Rating" to cfg(), "Tag" to cfg(), "Image" to cfg(), "Email" to cfg(),
        )
    }

    /** documents the converters run on (the same for every case, not stored in the vectors) */
    private val convertDocuments: List<DataDocument> by lazy {
        val values: List<Any?> = (selectDisplayStrings + booleanStrings + colorStrings + durationStrings + dateFormatStrings + userStrings + percentStrings.take(12) +
            listOf("Ano", "ANO", "sí", "да", "はい", "No", "50 %", "1.5", "abc", "xxx")).distinct() +
            listOf(5L, 3600000L, 90061000L, -3600000L, 0L, 5, 1.5, 3600000.9, Double.NaN, BigDecimal("12.5"), BigDecimal("7200000"), true, false,
                Date(1710236400000), Date(0), mutableListOf("a", "b"), mutableListOf<Any?>(1L, "b"), mutableListOf<Any?>(), mutableListOf<Any?>("Alpha", "x"),
                mutableListOf<Any?>("a", null), DataDocument("k", "v"), Point(Position(1.0, 2.0)))
        values.map { DataDocument("a1", it).also { d -> d["other"] = "o" } } + listOf(DataDocument("other", "o"), DataDocument("a1", null))
    }

    private fun convertCases(): List<MutableMap<String, Any?>> {
        val cases = mutableListOf<MutableMap<String, Any?>>()
        for ((fromType, fromConfig) in convertAttributes) {
            for ((toType, toConfig) in convertAttributes) {
                if (fromType == toType && fromConfig == toConfig) continue
                for (userLocale in listOf("en", "cs", "hu", "ja", null, "xx", "cz")) {
                    val pair = setOf(fromType, toType)
                    if (userLocale != "en" && pair.none { it == "Duration" || it == "DateTime" }) continue
                    if (userLocale !in listOf("en", "cs") && pair.none { it == "Duration" }) continue
                    cases += case("kind" to "convert", "fromId" to "a1", "fromType" to fromType, "fromConfig" to enc(fromConfig), "toId" to "a1", "toType" to toType,
                        "toConfig" to enc(toConfig), "userLocale" to userLocale)
                }
            }
        }
        // a new attribute id
        cases += case("kind" to "convert", "fromId" to "a1", "fromType" to "None", "fromConfig" to null, "toId" to "a2", "toType" to "Boolean", "toConfig" to enc(cfg()),
            "userLocale" to "en")
        return cases
    }

    fun write(file: File, cases: List<Map<String, Any?>>) {
        GZIPOutputStream(file.outputStream()).use { mapper.writeValue(it, cases) }
    }

    @Suppress("UNCHECKED_CAST")
    fun read(input: InputStream): List<Map<String, Any?>> = GZIPInputStream(input).use { mapper.readValue(it, List::class.java) as List<Map<String, Any?>> }

    /** runs [call] in the zone the vectors were recorded in */
    fun <T> inZone(call: () -> T): T {
        val original = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(ZONE))
        try {
            return call()
        } finally {
            TimeZone.setDefault(original)
        }
    }
}
