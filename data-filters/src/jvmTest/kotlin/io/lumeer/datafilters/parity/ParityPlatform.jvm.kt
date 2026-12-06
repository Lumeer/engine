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

import java.io.File
import java.io.InputStream
import java.util.TimeZone
import java.util.zip.GZIPInputStream

internal actual fun loadVectors(property: String, resource: String): Any? {
    val path = System.getProperty(property)
    val text = if (path != null) readText(File(path).inputStream(), path.endsWith(".gz")) else readText(Json::class.java.getResourceAsStream(resource)!!, true)
    return Json(text).parse()
}

private fun readText(input: InputStream, gzip: Boolean): String = (if (gzip) GZIPInputStream(input) else input).use { it.readBytes().decodeToString() }

internal actual fun <T> withSystemZone(zone: String?, block: () -> T): T {
    val originalZone = TimeZone.getDefault()
    zone?.let { TimeZone.setDefault(TimeZone.getTimeZone(it)) }
    try {
        return block()
    } finally {
        TimeZone.setDefault(originalZone)
    }
}
