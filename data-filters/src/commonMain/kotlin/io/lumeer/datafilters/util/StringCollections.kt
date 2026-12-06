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

/*
 * A map and a set with string keys for the hot paths of the filter (ids): a JS Map / Set on JS, where Kotlin's HashMap
 * computes the hash code of a string again on every lookup, a HashMap / HashSet on the JVM.
 */

internal expect class StringMap<V>() {
    operator fun get(key: String): V?
    operator fun set(key: String, value: V)
}

internal expect class StringSet() {
    /** true when [value] was not in the set */
    fun add(value: String): Boolean
    operator fun contains(value: String): Boolean
}
