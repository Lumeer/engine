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
package io.lumeer.datafilters.storage

import io.lumeer.datafilters.date.Civil

/*
 * Dates as the engine stores them (java.util.Date) and sends them in decoded queries: ISO strings with milliseconds and
 * an offset, as DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS" + Z / O / x / X) parses and formats them with
 * ResolverStyle.SMART.
 */

private val ISO_DATE = Regex("^(\\+[0-9]{5,19}|[0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})\\.([0-9]{3})(.*)$")

/** Z (+HHMM), x (+HH, +HHmm), X (Z, +HH, +HHmm) */
private val NUMERIC_OFFSET = Regex("^([+-])([0-9]{2})([0-9]{2})?$")

/** O: localized offset, GMT, GMT+H, GMT+HH:mm, GMT+HH:mm:ss */
private val GMT_OFFSET = Regex("^GMT(?:([+-])([0-9]{1,2})(?::([0-9]{2})(?::([0-9]{2}))?)?)?$")

private const val MAX_OFFSET_SECONDS = 18 * 3600

/** offset in seconds, null when the text is not an offset of the patterns */
private fun parseOffset(text: String): Int? {
    if (text == "Z") return 0
    val match = NUMERIC_OFFSET.matchEntire(text) ?: GMT_OFFSET.matchEntire(text) ?: return null
    val sign = match.groupValues[1]
    if (sign.isEmpty()) return 0 // GMT
    val hours = match.groupValues[2].toInt()
    val minutes = match.groupValues[3].ifEmpty { "0" }.toInt()
    val seconds = match.groupValues.getOrNull(4)?.ifEmpty { "0" }?.toInt() ?: 0
    if (hours > 18 || minutes > 59 || seconds > 59) return null
    val total = hours * 3600 + minutes * 60 + seconds
    if (total > MAX_OFFSET_SECONDS) return null
    return if (sign == "-") -total else total
}

/**
 * Epoch millis of a stored ISO date string, null when it is not one. Throws IllegalArgumentException when the instant
 * does not fit in epoch millis (java.util.Date.from).
 */
fun parseStorageDate(text: String): Long? {
    val match = ISO_DATE.matchEntire(text) ?: return null
    val values = match.groupValues
    val year = values[1].removePrefix("+").toLongOrNull() ?: return null
    if (year < 1 || year > 999_999_999) return null
    val month = values[2].toInt()
    var day = values[3].toInt()
    val hour = values[4].toInt()
    val minute = values[5].toInt()
    val second = values[6].toInt()
    val millis = values[7].toLong()
    val offset = parseOffset(values[8]) ?: return null
    if (month !in 1..12 || day !in 1..31 || minute > 59 || second > 59) return null
    var extraDays = 0
    if (hour == 24) {
        if (minute != 0 || second != 0 || millis != 0L) return null
        extraDays = 1
    } else if (hour > 23) {
        return null
    }
    day = minOf(day, Civil.daysInMonth(year, (month - 1).toLong()))
    val days = Civil.daysFromCivil(year, month, day) + extraDays
    val epochSecond = days * 86_400 + (if (hour == 24) 0 else hour) * 3600L + minute * 60L + second - offset
    // Instant.toEpochMilli
    return multiplyExact(epochSecond, 1000) ?.let { addExact(it, millis) } ?: throw IllegalArgumentException("long overflow")
}

private fun multiplyExact(a: Long, b: Long): Long? {
    val result = a * b
    return if (a != 0L && (result / a != b || (a == -1L && b == Long.MIN_VALUE))) null else result
}

private fun addExact(a: Long, b: Long): Long? {
    val result = a + b
    return if (((a xor result) and (b xor result)) < 0) null else result
}

/** A stored date (epoch millis) as decoded for clients: "yyyy-MM-dd'T'HH:mm:ss.SSSZ" in UTC. */
fun formatStorageDate(epochMillis: Long): String {
    val days = Civil.floorDiv(epochMillis, 86_400_000L)
    val dayMillis = epochMillis - days * 86_400_000L
    val (year, month, day) = Civil.civilFromDays(days)
    // yyyy is the year of era (1 BC is year 1), signed when it has more than four digits
    val yearOfEra = if (year >= 1) year else 1 - year
    val yearText = if (yearOfEra > 9999) "+$yearOfEra" else yearOfEra.toString().padStart(4, '0')
    fun two(value: Long) = value.toString().padStart(2, '0')
    return "$yearText-${two(month.toLong())}-${two(day.toLong())}T${two(dayMillis / 3_600_000)}:${two(dayMillis / 60_000 % 60)}:" +
        "${two(dayMillis / 1000 % 60)}.${(dayMillis % 1000).toString().padStart(3, '0')}+0000"
}