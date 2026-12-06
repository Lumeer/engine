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

import io.lumeer.datafilters.datavalue.AddressDataValue
import io.lumeer.datafilters.date.DateLocale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Patterns that java.util.regex accepts but JS RegExp in unicode mode (Kotlin/JS) does not. */
class RegexCompatibilityTest {

    @Test
    fun escapedPatternsCompile() {
        val text = "a-b.c/d(e)[f]{g}*+?^$|\\"
        assertTrue(Regex(escapeRegex(text)).matches(text))
        assertTrue(Regex("[" + escapeRegex("-.,") + "]").matches("-"))
    }

    @Test
    fun regexEndMatchesOnlyAtTheEnd() {
        assertTrue(Regex("ab$REGEX_END").containsMatchIn("xab"))
        assertTrue(!Regex("ab$REGEX_END").containsMatchIn("ab\n"))
    }

    @Test
    fun matchWordCompiles() {
        assertEquals("úterý", DateLocale.MATCH_WORD.find("úterý 12")?.value)
    }

    @Test
    fun localeDataCompiles() {
        // the locales with patterns that needed changes for JS
        for (key in listOf("pt", "pt-br", "ru", "cs", "fr")) {
            assertTrue(DateLocale.supported(key).abbr.isNotEmpty())
        }
    }

    @Test
    fun arraysAreNotAddresses() {
        val fields = listOf("street", "city")
        assertEquals("", AddressDataValue(arrayOf("Main", "Brno"), fields).format())
        assertEquals("", AddressDataValue(listOf("Main", "Brno"), fields).format())
        assertEquals("Main, Brno", AddressDataValue(mapOf("street" to "Main", "city" to "Brno"), fields).format())
    }
}
