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

/*
 * Coordinates as the engine stores them (a GeoJSON Point created by the JVM layer): the parsing of the former
 * io.lumeer.core.util.coordinates.CoordinatesParser (after the GBIF parser), with its Java regex and number semantics.
 * The FE parses coordinates differently (CoordinatesDataValue, parseCoordinates); this is the storage behaviour.
 */

/** end of input, or before a final line terminator, like Java's $ without MULTILINE */
private val END = "(?=(?:\\r\\n|[\\n\\r" + Char(0x85) + Char(0x2028) + Char(0x2029) + "])?$)"
private const val S = """[ \t\n\x0B\f\r]"""
private const val DEGREE = """(?:°|[dD]|º| |[gG]|[oO])"""
private const val MINUTE = """(?:'|[mM]| |´|’|′)"""
private const val DMS = """$S*([0-9]{1,3})$S*$DEGREE$S*([0-6]?[0-9])$S*$MINUTE$S*(?:([0-6]?[0-9](?:[,.][0-9]+)?)$S*(?:"|''|[sS]|´´|″)?)?$S*"""
private const val DM = """$S*([0-9]{1,3})$S*$DEGREE$S*(?:([0-6]?[0-9](?:[,.][0-9]+)?)$S*$MINUTE?)?$S*"""
private const val D = """$S*([0-9]{1,3}(?:[,.][0-9]+)?)$S*(?:°|[dD]|º| |[gG]|[oO]|)$S*"""
private const val DIRECTION = "([NSEOWnseow])"
private val DMS_SINGLE = Regex("^$DMS$END")
private val DM_SINGLE = Regex("^$DM$END")
private val D_SINGLE = Regex("^$D$END")
private val DMS_COORD = Regex("^$DMS$DIRECTION[ ,;/]?$DMS$DIRECTION$END")
private const val POSITIVE = "NEO"

/** NumberParser.parseDouble: Double.parseDouble, else the German number format over the whole (trimmed) text */
internal fun parseCoordinateNumber(value: String?): Double? {
    val trimmed = value?.let { javaTrim(it) }
    if (trimmed.isNullOrEmpty()) return null
    javaParseDouble(value)?.let { return it }
    val (number, end) = javaParseNumber(trimmed, JavaNumberFormat.germany, false) ?: return null
    if (end != trimmed.length) return null
    return when (number) {
        is StoredNumber.LongValue -> number.value.toDouble()
        is StoredNumber.DoubleValue -> number.value
        is StoredNumber.DecimalValue -> null
    }
}

/** Latitude and longitude parsed from a stored text (CoordinatesParser.parseVerbatimCoordinates), null when it is not one. */
fun parseStorageCoordinates(coordinates: String?): Pair<Double, Double>? {
    if (coordinates.isNullOrEmpty()) return null
    val match = DMS_COORD.find(coordinates)
    if (match != null) {
        val dir1 = match.groupValues[4]
        val dir2 = match.groupValues[8]
        val c1 = coordinate(match, 1, 2, 3, dir1)
        val c2 = coordinate(match, 5, 6, 7, dir2)
        return when {
            isLatitude(dir1) && !isLatitude(dir2) -> validateAndRound(c1, c2)
            !isLatitude(dir1) && isLatitude(dir2) -> validateAndRound(c2, c1)
            else -> null
        }
    } else if (coordinates.length > 4) {
        for (delimiter in ",;/ ") {
            if (coordinates.count { it == delimiter } == 1) {
                val parts = coordinates.split(delimiter).filter { it.isNotEmpty() } // StringUtils.split
                if (parts.size == 2) {
                    return parseLatLng(parts[0], parts[1])
                }
            }
        }
    }
    return null
}

private fun parseLatLng(latitude: String, longitude: String): Pair<Double, Double>? {
    if (latitude.isEmpty() || longitude.isEmpty()) return null
    var lat = parseCoordinateNumber(latitude)
    var lng = parseCoordinateNumber(longitude)
    if (lat == null || lng == null) {
        lat = parseDms(latitude, true) ?: return null
        lng = parseDms(longitude, false) ?: return null
    }
    return validateAndRound(lat, lng)
}

private fun validateAndRound(latitude: Double, longitude: Double): Pair<Double, Double>? {
    val lat = roundTo6Decimals(latitude)
    val lng = roundTo6Decimals(longitude)
    if (javaCompare(lat, latitude) != 0 || javaCompare(lng, longitude) != 0) return null
    if (javaCompare(lat, 0.0) == 0 && javaCompare(lng, 0.0) == 0) return 0.0 to 0.0
    if (inRange(lat, lng)) return lat to lng
    // a latitude out of range, but in the range of longitudes: swapped coordinates
    if (javaCompare(lat, 90.0) > 0 || javaCompare(lat, -90.0) < 0) {
        if (inRange(lng, lat)) return lng to lat
    }
    return null
}

/** one DMS coordinate, null where the Java code threw IllegalArgumentException */
private fun parseDms(text: String, latitude: Boolean): Double? {
    val directions = if (latitude) "NS" else "EOW"
    var coordinate = javaTrim(text).uppercase()
    if (coordinate.length > 3) {
        var direction = 'n'
        if (directions.contains(coordinate[0])) {
            direction = coordinate[0]
            coordinate = coordinate.substring(1)
        } else if (directions.contains(coordinate[coordinate.length - 1])) {
            direction = coordinate[coordinate.length - 1]
            coordinate = coordinate.substring(0, coordinate.length - 1)
        }
        DMS_SINGLE.find(coordinate)?.let { return coordinate(it, 1, 2, 3, direction.toString()) }
        DM_SINGLE.find(coordinate)?.let { return coordinate(it, 1, 2, null, direction.toString()) }
        D_SINGLE.find(coordinate)?.let { return coordinate(it, 1, null, null, direction.toString()) }
    }
    return null
}

private fun inRange(lat: Double, lng: Double): Boolean =
    javaCompare(lat, 90.0) <= 0 && javaCompare(lat, -90.0) >= 0 && javaCompare(lng, 180.0) <= 0 && javaCompare(lng, -180.0) >= 0

private fun isLatitude(direction: String): Boolean = "NS".contains(direction.uppercase())

private fun sign(direction: String): Int = if (POSITIVE.contains(direction.uppercase())) 1 else -1

private fun group(match: MatchResult, index: Int?): Double? = index?.let { match.groups[it]?.value }?.let { parseCoordinateNumber(it) }

private fun coordinate(match: MatchResult, degrees: Int, minutes: Int?, seconds: Int?, direction: String): Double {
    val degree = group(match, degrees) ?: throw NullPointerException()
    val value = degree + (group(match, minutes) ?: 0.0) / 60 + (group(match, seconds) ?: 0.0) / 3600
    return roundTo6Decimals(sign(direction) * value)
}

/** six decimals (~1 m), Math.round(x * 10^6) / 10^6 */
private fun roundTo6Decimals(value: Double): Double = javaRound(value * 1_000_000.0).toDouble() / 1_000_000.0