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
package io.lumeer.datafilters.util

internal actual fun numberToJsString(value: Double): String = js("String(value)") as String

internal actual fun jsToFixed(value: Double, digits: Int): String = value.asDynamic().toFixed(digits) as String

internal actual fun normalizeNfd(value: String): String = value.asDynamic().normalize("NFD") as String

// a Kotlin Map (a JS object in the original) prints as "{a=1}" with String(); plain JS objects and Kotlin objects keep String()
internal actual fun objectToJsString(value: Any): String = if (value is Map<*, *>) "[object Object]" else js("String(value)") as String
