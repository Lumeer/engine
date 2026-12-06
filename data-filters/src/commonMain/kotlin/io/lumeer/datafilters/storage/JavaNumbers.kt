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

import kotlin.math.floor

/*
 * The engine stores attribute values with the types java.text.DecimalFormat, java.lang.Long / Double and
 * java.math.BigDecimal gave them. These functions reproduce that parsing exactly (also its quirks: a "+" exponent sign
 * ends the number, a grouping separator in the integer part is skipped), so the stored types do not change.
 */

/** A number as java.text.DecimalFormat and the storage code returned it: a Long, a Double or a BigDecimal. */
sealed interface StoredNumber {
    /** java.lang.Long */
    data class LongValue(val value: Long) : StoredNumber {
        override fun toString(): String = value.toString()
    }

    /** java.lang.Double */
    data class DoubleValue(val value: Double) : StoredNumber

    /**
     * java.math.BigDecimal: [unscaled] digits (without sign, "0" for zero) times 10^-[scale]; the JVM layer creates
     * new BigDecimal(new BigInteger(unscaled), scale), negated when [negative].
     */
    data class DecimalValue(val negative: Boolean, val unscaled: String, val scale: Int) : StoredNumber {
        val isZero: Boolean get() = unscaled.all { it == '0' }

        /** BigDecimal.movePointLeft(places): scale max(scale + places, 0) */
        fun movePointLeft(places: Int): DecimalValue {
            val newScale = scale.toLong() + places
            return if (newScale >= 0) {
                DecimalValue(negative, unscaled, checkScale(newScale))
            } else {
                DecimalValue(negative, if (isZero) "0" else unscaled + "0".repeat((-newScale).toInt()), 0)
            }
        }

        companion object {
            fun of(value: Long): DecimalValue = DecimalValue(value < 0, value.toString().removePrefix("-"), 0)
        }
    }
}

private fun checkScale(scale: Long): Int {
    if (scale < Int.MIN_VALUE || scale > Int.MAX_VALUE) throw ArithmeticException(if (scale > Int.MAX_VALUE) "Underflow" else "Overflow")
    return scale.toInt()
}

private val INFINITY = Char(0x221E).toString()

/**
 * The parts of a java.text.DecimalFormat (number instance of a locale) its parse method uses. [english] is the format
 * of the server locale (en_US), [germany] the one CoordinatesParser falls back to; the JVM layer reads the others from
 * DecimalFormat / DecimalFormatSymbols.
 */
class JavaNumberFormat(
    val decimalSeparator: Char = '.',
    val groupingSeparator: Char = ',',
    val groupingUsed: Boolean = true,
    val exponentSeparator: String = "E",
    val minusSign: String = "-",
    val positivePrefix: String = "",
    val negativePrefix: String = "-",
    val positiveSuffix: String = "",
    val negativeSuffix: String = "",
    val nan: String = "NaN",
    val infinity: String = INFINITY,
    val zeroDigit: Char = '0',
    val parseIntegerOnly: Boolean = false,
) {
    fun integerOnly(): JavaNumberFormat = JavaNumberFormat(
        decimalSeparator, groupingSeparator, groupingUsed, exponentSeparator, minusSign, positivePrefix, negativePrefix,
        positiveSuffix, negativeSuffix, nan, infinity, zeroDigit, parseIntegerOnly = true,
    )

    companion object {
        val english = JavaNumberFormat()
        val germany = JavaNumberFormat(decimalSeparator = ',', groupingSeparator = '.')
    }
}

/** DigitList of java.text: significant [digits] with the decimal point at [decimalAt] */
internal class JavaDigitList(val digits: String, val decimalAt: Int) {

    /** DigitList.fitsIntoLong */
    fun fitsIntoLong(isPositive: Boolean, ignoreNegativeZero: Boolean): Boolean {
        val trimmed = digits.trimEnd('0')
        if (trimmed.isEmpty()) return isPositive || ignoreNegativeZero
        if (decimalAt < trimmed.length || decimalAt > 19) return false
        if (decimalAt < 19) return true
        val longMin = "9223372036854775808"
        for (i in trimmed.indices) {
            if (trimmed[i] > longMin[i]) return false
            if (trimmed[i] < longMin[i]) return true
        }
        if (trimmed.length < decimalAt) return true
        return !isPositive
    }

    /** DigitList.getLong (after fitsIntoLong) */
    fun toLong(): Long {
        val trimmed = digits.trimEnd('0')
        if (trimmed == "9223372036854775808" && decimalAt == 19) return Long.MIN_VALUE
        return (trimmed + "0".repeat((decimalAt - trimmed.length).coerceAtLeast(0))).ifEmpty { "0" }.toLong()
    }

    /** DigitList.getDouble */
    fun toDouble(): Double = if (digits.isEmpty()) 0.0 else "0.${digits}E$decimalAt".toDouble()

    /** DigitList.getBigDecimal */
    fun toDecimal(negative: Boolean): StoredNumber.DecimalValue {
        if (digits.isEmpty()) {
            val scale = -decimalAt.toLong()
            if (scale < Int.MIN_VALUE || scale > Int.MAX_VALUE) throw NumberFormatException("Scale out of range.")
            return StoredNumber.DecimalValue(negative, "0", scale.toInt())
        }
        if (decimalAt == digits.length) return StoredNumber.DecimalValue(negative, digits, 0)
        val shift = decimalAt - digits.length // int arithmetic, as in DigitList
        return StoredNumber.DecimalValue(negative, digits, checkScale(0L - shift))
    }
}

/** The result of DecimalFormat.subparse */
internal class JavaParsed(val positive: Boolean, val infinite: Boolean, val digits: JavaDigitList, val end: Int)

/** java.lang.Double.parseDouble, null instead of NumberFormatException */
internal expect fun javaParseDouble(value: String): Double?

/** NumberFormat.getIntegerInstance() of the default locale (JS: en) */
internal expect fun platformIntegerFormat(): JavaNumberFormat

/** Double.toString (JS: the same digits, which may differ from Java in the last digit) */
internal expect fun javaDoubleString(value: Double): String

/** DecimalFormat("0") with 340 fraction digits in English: all digits, no exponent (JS: the shortest digits) */
internal expect fun javaPlainDouble(value: Double): String

private fun saturatingAdd(a: Long, b: Long): Long {
    val sum = a + b
    return if (((a xor sum) and (b xor sum)) < 0) (if (a > 0) Long.MAX_VALUE else Long.MIN_VALUE) else sum
}

/** DecimalFormat.subparse */
internal fun javaSubparse(
    text: String,
    start: Int,
    format: JavaNumberFormat,
    isExponent: Boolean,
    positivePrefix: String = format.positivePrefix,
    negativePrefix: String = format.negativePrefix,
): JavaParsed? {
    var position = start
    var gotPositive = text.startsWith(positivePrefix, position)
    var gotNegative = text.startsWith(negativePrefix, position)
    if (gotPositive && gotNegative) {
        if (positivePrefix.length > negativePrefix.length) gotNegative = false
        else if (positivePrefix.length < negativePrefix.length) gotPositive = false
    }
    position += when {
        gotPositive -> positivePrefix.length
        gotNegative -> negativePrefix.length
        else -> return null
    }
    var infinite = false
    val digits = StringBuilder()
    var decimalAt = 0
    if (!isExponent && text.startsWith(format.infinity, position)) {
        position += format.infinity.length
        infinite = true
    } else {
        var sawDecimal = false
        var sawDigit = false
        var exponent = 0L
        var digitCount = 0
        var backup = -1
        while (position < text.length) {
            val ch = text[position]
            var digit = ch - format.zeroDigit
            if (digit < 0 || digit > 9) digit = ch.digitToIntOrNull() ?: -1
            if (digit == 0) {
                backup = -1
                sawDigit = true
                if (digits.isEmpty()) {
                    if (sawDecimal) decimalAt--
                } else {
                    digitCount++
                    digits.append('0')
                }
            } else if (digit in 1..9) {
                sawDigit = true
                digitCount++
                digits.append('0' + digit)
                backup = -1
            } else if (!isExponent && ch == format.decimalSeparator) {
                if (format.parseIntegerOnly || sawDecimal) break
                decimalAt = digitCount
                sawDecimal = true
            } else if (!isExponent && ch == format.groupingSeparator && format.groupingUsed) {
                if (sawDecimal) break
                backup = position
            } else if (!isExponent && format.exponentSeparator.isNotEmpty() && text.startsWith(format.exponentSeparator, position)) {
                val parsed = javaSubparse(text, position + format.exponentSeparator.length, format, true, "", format.minusSign)
                if (parsed != null) {
                    exponent = if (parsed.digits.fitsIntoLong(parsed.positive, true)) {
                        parsed.digits.toLong().let { if (parsed.positive) it else -it }
                    } else {
                        if (parsed.positive) Long.MAX_VALUE else Long.MIN_VALUE
                    }
                    position = parsed.end
                }
                break
            } else {
                break
            }
            position++
        }
        if (backup != -1) position = backup
        if (!sawDecimal) decimalAt = digitCount
        if (exponent != 0L) {
            val shifted = saturatingAdd(decimalAt.toLong(), exponent)
            decimalAt = shifted.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        }
        if (!sawDigit && digitCount == 0) return null
    }
    if (!isExponent) {
        if (gotPositive) gotPositive = text.startsWith(format.positiveSuffix, position)
        if (gotNegative) gotNegative = text.startsWith(format.negativeSuffix, position)
        if (gotPositive && gotNegative) {
            if (format.positiveSuffix.length > format.negativeSuffix.length) gotNegative = false
            else if (format.positiveSuffix.length < format.negativeSuffix.length) gotPositive = false
        }
        if (gotPositive == gotNegative) return null
        position += if (gotPositive) format.positiveSuffix.length else format.negativeSuffix.length
    }
    return JavaParsed(gotPositive, infinite, JavaDigitList(digits.toString(), decimalAt), position)
}

/**
 * DecimalFormat.parse(text, position) from [start]: the number and the end position, null when nothing was parsed
 * (NumberFormat.parse(String) throws ParseException then). [bigDecimal]: setParseBigDecimal(true).
 */
internal fun javaParseNumber(text: String, format: JavaNumberFormat, bigDecimal: Boolean, start: Int = 0): Pair<StoredNumber, Int>? {
    if (format.nan.isNotEmpty() && text.startsWith(format.nan, start)) return StoredNumber.DoubleValue(Double.NaN) to start + format.nan.length
    val parsed = javaSubparse(text, start, format, false) ?: return null
    if (parsed.infinite) return StoredNumber.DoubleValue(if (parsed.positive) Double.POSITIVE_INFINITY else Double.NEGATIVE_INFINITY) to parsed.end
    val digits = parsed.digits
    if (bigDecimal) return digits.toDecimal(!parsed.positive) to parsed.end
    return if (digits.fitsIntoLong(parsed.positive, format.parseIntegerOnly)) {
        val value = digits.toLong()
        StoredNumber.LongValue(if (parsed.positive || value == Long.MIN_VALUE) value else -value) to parsed.end
    } else {
        val value = digits.toDouble()
        StoredNumber.DoubleValue(if (parsed.positive) value else -value) to parsed.end
    }
}

/** String.trim() of Java: removes characters up to U+0020 */
fun javaTrim(value: String): String = value.trim { it <= ' ' }

/** String.split(regex) of Java for a plain one character separator: trailing empty strings are removed */
fun javaSplit(value: String, separator: Char): List<String> {
    if (value.indexOf(separator) < 0) return listOf(value)
    return value.split(separator).dropLastWhile { it.isEmpty() }
}

/** Math.round(double) of Java: floor(x + 1/2) computed exactly, saturated to the Long range, 0 for NaN */
fun javaRound(value: Double): Long {
    if (value.isNaN()) return 0
    val floor = floor(value)
    return (if (value - floor >= 0.5) floor + 1 else floor).toLong()
}

/** Double.compare of Java (-0.0 is less than 0.0, NaN is equal to NaN and greater than everything) */
fun javaCompare(a: Double, b: Double): Int = when {
    a < b -> -1
    a > b -> 1
    else -> {
        val aBits = if (a.isNaN()) 0x7ff8000000000000L else a.toRawBits()
        val bBits = if (b.isNaN()) 0x7ff8000000000000L else b.toRawBits()
        if (aBits == bBits) 0 else if (aBits < bBits) -1 else 1
    }
}