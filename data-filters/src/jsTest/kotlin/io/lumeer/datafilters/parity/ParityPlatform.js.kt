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

import io.lumeer.datafilters.date.TimeZones
import kotlin.test.assertEquals

/*
 * jsNodeTest runs the tests as an ES module in Node, so there is no require(); process.getBuiltinModule (Node 22.3+) loads
 * fs and zlib. Gradle passes the paths of the vectors in environment variables (build.gradle.kts).
 */
private fun builtin(name: String): dynamic = js("process.getBuiltinModule(name)")

private fun env(name: String): String? = js("process.env[name]") as String?

/** The vectors as parsed by JSON.parse (plain JS objects and arrays) */
internal fun loadRawVectors(property: String): dynamic {
    val path = env(property) ?: error("environment variable $property is not set (run the tests with Gradle)")
    val bytes = builtin("node:fs").readFileSync(path)
    val text = (if (path.endsWith(".gz")) builtin("node:zlib").gunzipSync(bytes) else bytes).toString("utf8") as String
    return JSON.parse<dynamic>(text)
}

internal actual fun loadVectors(property: String, resource: String): Any? = fromJs(loadRawVectors(property))

/** JSON.parse result -> LinkedHashMap / ArrayList; strings, numbers and booleans as they are */
private fun fromJs(value: dynamic): Any? = when {
    value == null -> null
    js("Array.isArray(value)") as Boolean -> (value as Array<dynamic>).mapTo(ArrayList()) { fromJs(it) }
    jsTypeOf(value) == "object" -> {
        val map = LinkedHashMap<String, Any?>()
        for (key in js("Object.keys(value)") as Array<String>) map[key] = fromJs(value[key])
        map
    }
    else -> value
}

/** The zone of the Node process is set by Gradle (TZ), it cannot change at runtime */
internal actual fun <T> withSystemZone(zone: String?, block: () -> T): T {
    if (zone != null) assertEquals(zone, TimeZones.systemZone(), "the vectors need TZ=$zone")
    return block()
}
