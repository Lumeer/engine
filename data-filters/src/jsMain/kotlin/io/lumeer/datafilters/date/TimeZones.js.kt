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

import kotlin.js.Date

/**
 * Time zone rules from the platform Intl API (the browser's or Node's ICU time zone data), matching TimeZones.jvm.kt:
 * IANA region ids (case-sensitive, as java.time ZoneId.of) and the fixed offset ids java.time accepts
 * (Z, +01, +01:00, UTC+1, GMT-05:30, ...).
 */
internal actual object TimeZones {

    private const val SECOND = 1_000L
    private const val MINUTE = 60 * SECOND
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    /** 1800-01-01T00:00Z: before it every zone keeps its first (LMT) offset, and ICU would switch to the Julian calendar */
    private const val MIN_RULES_MILLIS = -5_364_662_400_000L

    /** Beyond JS Date range the yearly rules repeat every 400 years (146097 days) */
    private const val MAX_RULES_MILLIS = 8_000_000_000_000_000L
    private const val GREGORIAN_CYCLE_MILLIS = 146_097L * DAY

    private sealed class Zone {
        class Fixed(val offsetMillis: Long, val abbreviation: String) : Zone()
        class Region(val id: String, val formatter: dynamic) : Zone() {
            /** offset of the UTC days without a transition (JS Map: day number -> offset millis), see [regionOffset] */
            val dayOffsets: dynamic = js("new Map()")

            val abbreviationFormatters: Array<dynamic> by lazy {
                ABBREVIATION_LOCALES.map { newFormatter(it, id, js("({timeZoneName: 'short'})")) }.toTypedArray()
            }
        }
    }

    private val zones = HashMap<String, Zone?>()

    /** Locales tried for a short zone name ("CET", "EST", "IST", "AEDT"); java.time prints GMT+hh:mm when none has one */
    private val ABBREVIATION_LOCALES = arrayOf("en-US", "en-GB", "en-IN", "en-AU")

    private val REGION_ID = Regex("[A-Za-z][A-Za-z0-9~/._+-]+")

    private var lastId: String? = null
    private var lastZone: Zone? = null

    /** null for an invalid zone (cached as well); the last zone asked for is kept, a formatting asks for one zone repeatedly */
    private fun zone(id: String): Zone? {
        if (id == lastId) return lastZone
        val zone = zones[id] ?: if (zones.containsKey(id)) null else resolve(id).also { zones[id] = it }
        lastId = id
        lastZone = zone
        return zone
    }

    private fun requireZone(id: String): Zone = zone(id) ?: throw IllegalArgumentException("Unknown time zone: $id")

    private fun resolve(id: String): Zone? {
        if (id == "Z") return Zone.Fixed(0L, "Z")
        if (id.startsWith("+") || id.startsWith("-")) return parseOffset(id)?.let { Zone.Fixed(it, formatOffsetId(it)) }
        for (prefix in arrayOf("UTC", "GMT", "UT")) {
            if (id == prefix) return Zone.Fixed(0L, prefix)
            if (id.startsWith(prefix) && (id[prefix.length] == '+' || id[prefix.length] == '-')) {
                val offset = parseOffset(id.substring(prefix.length)) ?: return null
                return Zone.Fixed(offset, if (offset == 0L) prefix else prefix + formatOffsetId(offset))
            }
        }
        if (!REGION_ID.matches(id)) return null
        val formatter = try {
            newFormatter(
                "en-US", id,
                js("({hourCycle: 'h23', era: 'short', year: 'numeric', month: 'numeric', day: 'numeric', hour: 'numeric', minute: 'numeric', second: 'numeric'})"),
            )
        } catch (e: Throwable) {
            return null
        }
        // Intl ignores the case of zone ids, java.time does not
        val resolved = formatter.resolvedOptions().timeZone as String
        if (resolved != id && resolved.lowercase() == id.lowercase()) return null
        return Zone.Region(id, formatter)
    }

    private fun newFormatter(locale: String, zone: String, options: dynamic): dynamic {
        options.timeZone = zone
        val intl: dynamic = js("Intl")
        return js("new intl.DateTimeFormat(locale, options)")
    }

    /** java.time ZoneOffset.of: ±h, ±hh, ±hhmm, ±hh:mm, ±hhmmss, ±hh:mm:ss, at most ±18:00 */
    private fun parseOffset(text: String): Long? {
        if (text.length < 2 || text[0] != '+' && text[0] != '-') return null
        val body = text.substring(1)
        // hh:mm and hh:mm:ss need the colons at 2 and 5, the other forms have none
        val colons = body.indices.filter { body[it] == ':' }
        if (colons != (if (body.length == 5) listOf(2) else if (body.length == 8) listOf(2, 5) else emptyList())) return null
        val digits = body.replace(":", "")
        if (!digits.all { it in '0'..'9' }) return null
        val (hours, minutes, seconds) = when (digits.length) {
            1, 2 -> Triple(digits.toInt(), 0, 0)
            4 -> Triple(digits.substring(0, 2).toInt(), digits.substring(2, 4).toInt(), 0)
            6 -> Triple(digits.substring(0, 2).toInt(), digits.substring(2, 4).toInt(), digits.substring(4, 6).toInt())
            else -> return null
        }
        if (hours > 18 || minutes > 59 || seconds > 59 || hours == 18 && (minutes > 0 || seconds > 0)) return null
        val total = hours * HOUR + minutes * MINUTE + seconds * SECOND
        return if (text[0] == '-') -total else total
    }

    /** ZoneOffset ids: Z, +01:00, -05:30, +05:30:15 */
    private fun formatOffsetId(offsetMillis: Long): String {
        if (offsetMillis == 0L) return "Z"
        val total = kotlin.math.abs(offsetMillis) / SECOND
        val sign = if (offsetMillis < 0) "-" else "+"
        val seconds = total % 60
        return sign + pad2(total / 3600) + ":" + pad2(total / 60 % 60) + if (seconds == 0L) "" else ":" + pad2(seconds)
    }

    private fun pad2(value: Long): String = if (value < 10) "0$value" else value.toString()

    actual fun systemZone(): String {
        val resolved = js("(new Intl.DateTimeFormat()).resolvedOptions().timeZone") as String?
        return if (resolved != null && isValidZone(resolved)) resolved else "UTC"
    }

    actual fun isValidZone(zone: String): Boolean = zone(zone) != null

    actual fun offsetMillis(zone: String, epochMillis: Long): Long = when (val z = requireZone(zone)) {
        is Zone.Fixed -> z.offsetMillis
        is Zone.Region -> regionOffset(z, epochMillis)
    }

    /**
     * The offset of the zone at [epochMillis]. Intl is slow (formatToParts), so the offset of a UTC day is cached when the
     * day has the same offset at its first and last second (no transition in it; zones do not change twice within a day).
     */
    private fun regionOffset(zone: Zone.Region, epochMillis: Long): Long {
        var instant = maxOf(epochMillis, MIN_RULES_MILLIS)
        while (instant > MAX_RULES_MILLIS) instant -= GREGORIAN_CYCLE_MILLIS
        while (instant < -MAX_RULES_MILLIS) instant += GREGORIAN_CYCLE_MILLIS
        val day = Civil.floorDiv(instant, DAY)
        val key = day.toDouble()
        val cached = zone.dayOffsets.get(key)
        if (cached != null) return (cached as Double).toLong()
        val dayStart = day * DAY
        val startOffset = intlOffset(zone, dayStart)
        if (startOffset == intlOffset(zone, dayStart + DAY - SECOND)) {
            if ((zone.dayOffsets.size as Int) >= MAX_CACHED_DAYS) zone.dayOffsets.clear()
            zone.dayOffsets.set(key, startOffset.toDouble())
            return startOffset
        }
        return intlOffset(zone, instant)
    }

    private const val MAX_CACHED_DAYS = 100_000

    /** the offset at [instant] (within the rules range) read from Intl */
    private fun intlOffset(zone: Zone.Region, instant: Long): Long {
        val seconds = Civil.floorDiv(instant, SECOND) * SECOND
        val parts = zone.formatter.formatToParts(Date(seconds.toDouble())).unsafeCast<Array<dynamic>>()
        var bc = false
        var year = 0L
        var month = 1L
        var day = 1L
        var hour = 0L
        var minute = 0L
        var second = 0L
        for (part in parts) {
            val value = part.value as String
            when (part.type as String) {
                "era" -> bc = value == "BC" || value == "B"
                "year" -> year = value.toLong()
                "month" -> month = value.toLong()
                "day" -> day = value.toLong()
                "hour" -> hour = value.toLong() % 24
                "minute" -> minute = value.toLong()
                "second" -> second = value.toLong()
            }
        }
        if (bc) year = 1 - year
        val wall = Civil.fieldsToMillis(year, month - 1, day, hour, minute, second)
        return wall - seconds
    }

    /** Same as java.time ZonedDateTime.ofLocal(local, zone, null): a gap moves forward by its length, an overlap takes the earlier offset */
    actual fun wallToEpochMillis(zone: String, wallMillis: Long): Long {
        val z = requireZone(zone)
        if (z is Zone.Fixed) return wallMillis - z.offsetMillis
        z as Zone.Region
        val before = regionOffset(z, wallMillis - DAY)
        val after = regionOffset(z, wallMillis + DAY)
        if (before == after) {
            val offset = regionOffset(z, wallMillis - before)
            if (offset == before) return wallMillis - before
            // a transition and its reversal within two days: fall back to the offset at the instant
            return wallMillis - regionOffset(z, wallMillis - offset)
        }
        val earlier = wallMillis - before
        val later = wallMillis - after
        val earlierValid = regionOffset(z, earlier) == before
        val laterValid = regionOffset(z, later) == after
        return when {
            earlierValid && laterValid -> minOf(earlier, later) // overlap: the earlier offset
            earlierValid -> earlier
            laterValid -> later
            else -> earlier // gap: wall + gap length in the offset after it
        }
    }

    actual fun zoneAbbreviation(zone: String, epochMillis: Long): String = when (val z = requireZone(zone)) {
        is Zone.Fixed -> z.abbreviation
        is Zone.Region -> regionAbbreviation(z, epochMillis)
    }

    private fun regionAbbreviation(zone: Zone.Region, epochMillis: Long): String {
        if (zone.id == "UTC" || zone.id == "Etc/UTC") return "UTC"
        val date = Date(maxOf(epochMillis, MIN_RULES_MILLIS).toDouble())
        for (formatter in zone.abbreviationFormatters) {
            val parts = formatter.formatToParts(date).unsafeCast<Array<dynamic>>()
            val name = parts.firstOrNull { it.type == "timeZoneName" }?.value as String? ?: continue
            if (!name.startsWith("GMT") && !name.startsWith("UTC")) return name
            if (name == "GMT" || name == "UTC") return name
        }
        val offset = regionOffset(zone, epochMillis)
        return if (offset == 0L) "GMT" else "GMT" + formatOffsetId(offset)
    }

    actual fun currentTimeMillis(): Long = Date.now().toLong()
}
