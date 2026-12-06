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

import io.lumeer.datafilters.model.ConstraintType
import io.lumeer.datafilters.number.Digits

/*
 * Storage encoding of attribute values (the former Java ConstraintManager): the types values get in the database and
 * the strings stored values are decoded to. Values keep the Java types the engine always stored, so this is the backend
 * behaviour, not the one of the DataValue API (serialize / parseInput), which differs (it is what 0.8.6 does in the FE):
 * for example "1.50" is stored as the decimal 1.50 and "50 %" of a Percentage attribute as 0.50, while
 * NumberDataValue.serialize gives "1.5" and PercentageDataValue.serialize "50".
 *
 * All decisions are here; the platform only takes its values apart and builds them ([StorageTypes]: in the engine
 * io.lumeer.core.constraint.ConstraintValues maps Java and BSON values to [StorageInput] and the results back to
 * Long / Double / BigDecimal, java.util.Date and GeoJSON Points).
 */

/** The Java class of a value, as far as the storage functions distinguish them */
enum class ValueKind {
    Null, String, Long, Double, BigDecimal,

    /** another java.lang.Number (Integer, Float...) */
    OtherNumber, Boolean, Date, Point,

    /** anything else (lists, documents...) */
    Other
}

/** What a storage function returns for a value */
sealed interface StoredValue {
    /** the value itself */
    data object Unchanged : StoredValue

    data class Number(val number: StoredNumber) : StoredValue

    data class Bool(val value: kotlin.Boolean) : StoredValue

    /** java.util.Date */
    data class DateTime(val epochMillis: Long) : StoredValue

    /** GeoJSON Point (EPSG:4326) with the position (latitude, longitude) */
    data class Coordinates(val latitude: Double, val longitude: Double) : StoredValue

    data class Text(val value: String) : StoredValue
}

/** A platform value as the storage functions see it */
class StorageInput(
    val kind: ValueKind,
    /** the value itself; its toString() is the text that is parsed */
    val value: Any?,
    /** epoch millis of a [ValueKind.Date] */
    val epochMillis: Long = 0,
    /** the coordinates of a [ValueKind.Point] (GeoJSON position) */
    val pointCoordinates: List<Double>? = null,
    /** the entries of a document (DataDocument), which may hold a GeoJSON point as {type, coordinates} */
    val document: Map<String, Any?>? = null,
) {
    /** value.toString() (Java's toString on the JVM) */
    val text: String get() = value?.toString() ?: ""
}

/** Takes platform values apart and builds them; no decisions are made here */
interface StorageTypes {
    fun read(value: Any?): StorageInput

    /** the platform value of a result other than [StoredValue.Unchanged] */
    fun create(stored: StoredValue): Any?
}

/** Constraint types the storage functions treat specially, by their stored names */
private object Types {
    val NUMBER: String? = ConstraintType.Number.value
    val PERCENTAGE: String? = ConstraintType.Percentage.value
    val DURATION: String? = ConstraintType.Duration.value
    val BOOLEAN: String? = ConstraintType.Boolean.value
    val DATE_TIME: String? = ConstraintType.DateTime.value
    val SELECT: String? = ConstraintType.Select.value
    val COORDINATES: String? = ConstraintType.Coordinates.value
}

private val NUMBER_STRING = Regex("^[-+]?[0-9]+([.,][0-9]+)?([Ee][+-]?[0-9]+)?$")

/** leading and trailing zeros are kept: such strings are not converted to numbers */
private val LEADING_ZERO = Regex("0[^.].*")

/**
 * Encoding and decoding of stored values. The functions on platform values ([encodeValue], [decodeValue]) need
 * [types]; the ones on [ValueKind] + text return what to store ([StoredValue]).
 *
 * @param numberFormat the number format of the server locale
 */
class ValueStorage(
    private val numberFormat: JavaNumberFormat,
    private val types: StorageTypes? = null,
) {

    private fun types(): StorageTypes = types ?: throw IllegalStateException("ValueStorage without StorageTypes")

    private fun result(input: StorageInput, stored: StoredValue): Any? = if (stored == StoredValue.Unchanged) input.value else types().create(stored)

    /** ConstraintManager.encode(value): number strings become numbers */
    fun encodeValue(value: Any?): Any? {
        val input = types().read(value)
        return if (input.kind == ValueKind.String) result(input, encode(input.kind, input.text)) else value
    }

    /** ConstraintManager.encode(value, constraint) ([tryHard] false) and encodeForFce ([tryHard] true), see [encode] */
    fun encodeValue(value: Any?, hasConstraint: Boolean, type: String?, tryHard: Boolean): Any? {
        if (value == null) return null
        val input = types().read(value)
        return result(input, encode(input.kind, input.text, hasConstraint, type, tryHard))
    }

    /**
     * ConstraintManager.decode(value, constraint): dates to ISO strings (UTC), decimals to their strings, GeoJSON points
     * to "lat, lng", values of Boolean attributes to booleans; other values stay.
     */
    fun decodeValue(value: Any?, hasConstraint: Boolean, type: String?): Any? {
        val input = types().read(value)
        when (input.kind) {
            ValueKind.Date -> return formatStorageDate(input.epochMillis)
            ValueKind.BigDecimal -> return input.text
            else -> {}
        }
        storagePointString(input)?.let { return it }
        if (hasConstraint && type == Types.BOOLEAN) return result(input, decode(input.kind, input.text, hasConstraint, type))
        return value
    }

    /** epoch millis of a date value, null for other values */
    internal fun dateMillis(value: Any?): Long? = types().read(value).let { if (it.kind == ValueKind.Date) it.epochMillis else null }

    internal fun newDate(epochMillis: Long): Any? = types().create(StoredValue.DateTime(epochMillis))

    /** whether the text looks like a number (it is then stored as one when it parses) */
    fun isNumber(value: String): Boolean = NUMBER_STRING.matches(value)

    /**
     * A number string as stored: a Long when it is an integer that fits, a BigDecimal when it fits in Decimal128,
     * otherwise a Double; null when it does not parse, has leading zeros or is infinite.
     */
    private fun encodeNumber(value: String, format: JavaNumberFormat, bigDecimal: Boolean): StoredNumber? {
        val trimmed = javaTrim(value)
        if (LEADING_ZERO.matches(trimmed)) return null
        val n2 = javaParseNumber(trimmed, format, false)?.first ?: return null
        val n1 = (if (bigDecimal) javaParseNumber(trimmed, format, true)?.first else n2) ?: return null
        if (n1 is StoredNumber.DecimalValue && !fitsDecimal128(n1)) {
            return if (n2 is StoredNumber.DoubleValue && n2.value.isInfinite()) null else n2
        }
        return if (n2 !is StoredNumber.DoubleValue && javaToString(n1) == javaToString(n2)) n2 else n1
    }

    /** encode(value) without a constraint: number strings become numbers */
    fun encode(kind: ValueKind, text: String): StoredValue {
        if (kind == ValueKind.String && isNumber(text)) {
            val number = encodeNumber(text.replaceFirst(",", ".").replace("e", "E"), numberFormat, true)
            return if (number == null) StoredValue.Unchanged else StoredValue.Number(number)
        }
        return StoredValue.Unchanged
    }

    /**
     * encode(value, constraint) ([tryHard] false) and encodeForFce ([tryHard] true): the value as stored for the
     * constraint type ([hasConstraint] false: no constraint, [type] null: a constraint without type).
     *
     * @param kind the Java class of the value, [ValueKind.Null] is returned unchanged
     * @param text value.toString()
     * @param selectFormat the integer number format of Select values, the one of the default locale when null (looked up only when needed)
     */
    fun encode(kind: ValueKind, text: String, hasConstraint: Boolean, type: String?, tryHard: Boolean, selectFormat: JavaNumberFormat? = null): StoredValue {
        if (kind == ValueKind.Null) return StoredValue.Unchanged
        if (!tryHard && (!hasConstraint || type == Types.NUMBER)) return encode(kind, text)

        if (tryHard || type == Types.PERCENTAGE || type == Types.DURATION) {
            if (kind == ValueKind.BigDecimal || kind == ValueKind.Long || kind == ValueKind.Double) return StoredValue.Unchanged
            if (kind == ValueKind.String) {
                if (type == Types.DURATION) {
                    return encode(kind, text)
                }
                encodePercentage(text)?.let { return StoredValue.Number(it) }
            }
            if (!tryHard) return encode(kind, text)
        }

        if (tryHard || type == Types.BOOLEAN) {
            if (kind == ValueKind.Boolean) return StoredValue.Unchanged
            val trimmed = javaTrim(text)
            if (trimmed.equals("true", ignoreCase = true)) return StoredValue.Bool(true)
            if (trimmed.equals("false", ignoreCase = true)) return StoredValue.Bool(false)
        }

        if (tryHard || type == Types.DATE_TIME) {
            if (kind == ValueKind.Date) return StoredValue.Unchanged
            parseStorageDate(javaTrim(text))?.let { return StoredValue.DateTime(it) }
        }

        if (hasConstraint && type == Types.SELECT) {
            return encodeSelect(kind, text, selectFormat ?: platformIntegerFormat())
        }

        if (tryHard || type == Types.COORDINATES) {
            if (kind == ValueKind.Point) return StoredValue.Unchanged
            if (kind == ValueKind.String) {
                parseStorageCoordinates(text)?.let { (lat, lng) -> return StoredValue.Coordinates(lat, lng) }
            }
        }

        return if (tryHard) encode(kind, text) else StoredValue.Unchanged
    }

    /** "50 %" as 0.50: a number followed by one percent sign (spaces removed) */
    private fun encodePercentage(text: String): StoredNumber.DecimalValue? {
        val value = javaTrim(text.replace(" ", ""))
        if (value.endsWith("%") && value.indexOf('%') == value.length - 1) {
            val number = (encode(ValueKind.String, value.substring(0, value.length - 1)) as? StoredValue.Number)?.number
            return when (number) {
                is StoredNumber.DecimalValue -> number.movePointLeft(2)
                is StoredNumber.LongValue -> StoredNumber.DecimalValue.of(number.value).movePointLeft(2)
                else -> null
            }
        }
        return null
    }

    /** Select values that are integers (exactly as written) are stored as Longs */
    private fun encodeSelect(kind: ValueKind, text: String, selectFormat: JavaNumberFormat): StoredValue {
        if (kind != ValueKind.String) return StoredValue.Unchanged // numbers as they are, other values are not numbers
        val number = encodeNumber(text, selectFormat.integerOnly(), false) ?: return StoredValue.Unchanged
        return if (javaToString(number) == text) StoredValue.Number(number) else StoredValue.Unchanged
    }

    /** decode(value, constraint) of values other than dates, decimals and points: Boolean attributes give whether the value is "true" (ignoring case) */
    fun decode(kind: ValueKind, text: String, hasConstraint: Boolean, type: String?): StoredValue {
        if (hasConstraint && type == Types.BOOLEAN) return StoredValue.Bool(kind != ValueKind.Null && text.equals("true", ignoreCase = true))
        return StoredValue.Unchanged
    }

    companion object {
        /** Long.toString / Double.toString (only NaN and the integral doubles matter here) / BigDecimal.toString of a plain integer */
        internal fun javaToString(number: StoredNumber): String = when (number) {
            is StoredNumber.LongValue -> number.value.toString()
            is StoredNumber.DoubleValue -> if (number.value.isNaN()) "NaN" else number.value.toString().let { if (it.contains('.') || it.contains('E') || it.contains('e') || it.contains('I')) it else "$it.0" }
            is StoredNumber.DecimalValue -> if (number.scale == 0) (if (number.negative && !number.isZero) "-" else "") + (number.unscaled.trimStart('0').ifEmpty { "0" }) else "${number.unscaled}E${-number.scale}"
        }
    }
}

/** "lat, lng" of a GeoJSON point (a Point or a document {type: "Point", coordinates}), null for other values */
internal fun storagePointString(input: StorageInput): String? {
    input.document?.let { document ->
        val type = document["type"] as String? // DataDocument.getString
        if (type != null && type == "Point" && document.containsKey("coordinates")) {
            // DataDocument.getArrayList("coordinates", Double.class): the list when its first item is a Double, else empty;
            // the other items are not checked, the old code concatenated them as they were ([14.5, 50] gives "14.5, 50")
            val list = document["coordinates"] as List<*>?
            val values: List<*> = if (list != null && list.isNotEmpty() && (list[0] ?: throw NullPointerException()) is Double) list as ArrayList<*> else emptyList<Any?>()
            val second = values[1]
            return javaDoubleString(values[0] as Double) + ", " + javaObjectString(second)
        }
        return null
    }
    // DecimalFormat digits of the coordinates, without exponent
    return input.pointCoordinates?.let { javaPlainDouble(it[0]) + ", " + javaPlainDouble(it[1]) }
}

/** String.valueOf(Object) of Java: Double.toString for a Double, toString for other values, "null" for null */
private fun javaObjectString(value: Any?): String = when (value) {
    null -> "null"
    is Double -> javaDoubleString(value)
    else -> value.toString()
}

private const val DECIMAL128_MAX_EXPONENT = 6111L
private const val DECIMAL128_MIN_EXPONENT = -6176L
private const val DECIMAL128_MAX_DIGITS = 34

/** 2^113: unscaled values must fit in 113 bits */
private const val DECIMAL128_MAX_UNSCALED = "10384593717069655257060992658440192"

/**
 * Whether new org.bson.types.Decimal128(BigDecimal) accepts the value: false where it throws NumberFormatException
 * (rounding would be inexact), [AssertionError] where it throws that (exponent or unscaled value out of range after
 * clamping), true otherwise. The stored value is the BigDecimal itself, not the clamped one.
 */
internal fun fitsDecimal128(value: StoredNumber.DecimalValue): Boolean {
    val significand = Digits.strip(value.unscaled)
    val isZero = significand == "0"
    val exponent = -value.scale.toLong()
    var digits = significand
    var newExponent = exponent
    when {
        exponent > DECIMAL128_MAX_EXPONENT -> {
            val diff = exponent - DECIMAL128_MAX_EXPONENT
            if (!isZero) {
                if (diff + significand.length > DECIMAL128_MAX_DIGITS) return false
                digits = significand + "0".repeat(diff.toInt())
            }
            newExponent = DECIMAL128_MAX_EXPONENT
        }
        exponent < DECIMAL128_MIN_EXPONENT -> {
            // only exact rounding: the removed digits must be zeros
            val diff = DECIMAL128_MIN_EXPONENT - exponent
            val kept = maxOf(0L, significand.length - diff).toInt()
            if (significand.substring(kept).any { it != '0' }) return false
            if (kept > 0) digits = significand.substring(0, kept)
            newExponent = DECIMAL128_MIN_EXPONENT
        }
        significand.length > DECIMAL128_MAX_DIGITS -> {
            // round(MathContext.DECIMAL128), only exact
            if (significand.substring(DECIMAL128_MAX_DIGITS).any { it != '0' }) return false
            newExponent = exponent + (significand.length - DECIMAL128_MAX_DIGITS)
            digits = significand.substring(0, DECIMAL128_MAX_DIGITS)
        }
    }
    if (newExponent < DECIMAL128_MIN_EXPONENT || newExponent > DECIMAL128_MAX_EXPONENT) {
        throw AssertionError("Exponent is out of range for Decimal128 encoding: $newExponent")
    }
    // BigInteger.bitLength() > 113: |x| >= 2^113, or |x| > 2^113 for a negative x
    val comparison = Digits.compare(digits, DECIMAL128_MAX_UNSCALED)
    if (comparison > 0 || (comparison == 0 && !(value.negative && !isZero))) {
        throw AssertionError("Unscaled roundedValue is out of range for Decimal128 encoding:$digits")
    }
    return true
}