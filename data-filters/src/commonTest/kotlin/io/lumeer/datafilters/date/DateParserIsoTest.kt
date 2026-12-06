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
package io.lumeer.datafilters.date

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The fast path for stored ISO instants gives the same dates as moment's general ISO parsing. */
class DateParserIsoTest {

    private fun pad(value: Int, length: Int) = value.toString().padStart(length, '0')

    @Test
    fun fastPathMatchesGeneralParsing() {
        val random = Random(7)
        val zones = listOf(null, "Europe/Prague", "America/New_York", "Australia/Lord_Howe", "UTC")
        val offsets = listOf("Z", "+0000", "+0100", "-0530", "+01:00", "-03:30", "+1400")
        var fast = 0
        repeat(3000) {
            val input = pad(random.nextInt(1960, 2100), 4) + "-" + pad(random.nextInt(0, 14), 2) + "-" + pad(random.nextInt(0, 32), 2) + "T" +
                pad(random.nextInt(0, 25), 2) + ":" + pad(random.nextInt(0, 61), 2) + ":" + pad(random.nextInt(0, 61), 2) + "." +
                pad(random.nextInt(0, 1000), 3) + offsets.random(random)
            val ctx = TimeContext(zones.random(random), 1_764_090_000_000L)
            val utc = random.nextBoolean()
            val general = DateParser.parseGeneral(input, utc, ctx)
            val parsed = DateParser.parseIsoInstant(input, utc, ctx) ?: return@repeat
            fast++
            assertEquals(general.isValid, parsed.isValid, input)
            assertEquals(general.valueOf, parsed.valueOf, input)
            assertEquals(general.format("YYYY-MM-DD HH:mm:ss.SSS Z dddd w"), parsed.format("YYYY-MM-DD HH:mm:ss.SSS Z dddd w"), input)
        }
        assertEquals(true, fast > 1000, "fast path used $fast times")
    }

    @Test
    fun otherInputsUseTheGeneralParsing() {
        val ctx = TimeContext(null, 0L)
        assertNotNull(DateParser.parseIsoInstant("2026-11-25T17:00:00.000Z", false, ctx))
        for (input in listOf("2026-11-25T17:00:00Z", "2026-02-30T17:00:00.000Z", "2026-11-25T24:00:00.000Z", "2026-11-25 17:00:00.000Z", "2026-11-25T17:00:00.000+01", "2026-11-25T17:00:00.0000Z")) {
            assertNull(DateParser.parseIsoInstant(input, false, ctx), input)
        }
    }
}
