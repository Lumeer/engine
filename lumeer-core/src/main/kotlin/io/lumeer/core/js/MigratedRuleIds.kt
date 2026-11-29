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
package io.lumeer.core.js

/**
 * Rule ids for the automation code migration. Rules created by old versions of the application have ids like
 * `1609919287010:0.04789023169553741`. The id is the key of the rule in the database, and a key with a dot cannot
 * be addressed in an update, so the migration moves such rules to an id without these characters.
 */
object MigratedRuleIds {

    private val UNSAFE = Regex("[.$:]")

    fun isUnsafe(ruleId: String): Boolean = UNSAFE.containsMatchIn(ruleId)

    /** The id without the unsafe characters, with a suffix when one of the [taken] ids already is the same. */
    fun safeId(ruleId: String, taken: Set<String>): String {
        val base = UNSAFE.replace(ruleId, "_")
        return generateSequence(0) { it + 1 }.map { if (it == 0) base else "${base}_$it" }.first { it !in taken }
    }
}
