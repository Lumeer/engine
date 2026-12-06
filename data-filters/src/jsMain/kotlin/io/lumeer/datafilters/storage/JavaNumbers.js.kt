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

import kotlin.math.pow

/** Java floating point literal (FloatingDecimal.readJavaFormatString) */
private val DECIMAL = Regex("^([+-]?)(NaN|Infinity|(?:[0-9]+\\.?[0-9]*|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?)[fFdD]?$")
private val HEX = Regex("^([+-]?)0[xX]([0-9a-fA-F]*)(?:\\.([0-9a-fA-F]*))?[pP]([+-]?[0-9]+)[fFdD]?$")

internal actual fun javaParseDouble(value: String): Double? {
    val text = value.trim { it <= ' ' }
    DECIMAL.matchEntire(text)?.let { match ->
        val (sign, number) = match.destructured
        if (number == "Infinity" && (text.endsWith('f') || text.endsWith('F') || text.endsWith('d') || text.endsWith('D'))) return null
        val parsed = when (number) {
            "NaN" -> return if (text.length == sign.length + 3) Double.NaN else null
            "Infinity" -> Double.POSITIVE_INFINITY
            else -> number.toDouble()
        }
        return if (sign == "-") -parsed else parsed
    }
    HEX.matchEntire(text)?.let { match ->
        val (sign, integer, fraction, exponent) = match.destructured
        if (integer.isEmpty() && fraction.isEmpty()) return null
        var mantissa = 0.0
        for (ch in integer + fraction) mantissa = mantissa * 16 + ch.digitToInt(16)
        val parsed = mantissa * 2.0.pow(exponent.toInt() - 4 * fraction.length)
        return if (sign == "-") -parsed else parsed
    }
    return null
}

internal actual fun platformIntegerFormat(): JavaNumberFormat = JavaNumberFormat.english.integerOnly()

/** the shortest digits of the value and the exponent of the first one (JS toExponential) */
private fun shortestDigits(value: Double): Pair<String, Int> {
    val exponential = kotlin.math.abs(value).asDynamic().toExponential() as String
    val (mantissa, exponent) = exponential.split('e')
    return mantissa.replace(".", "") to exponent.toInt()
}

private fun isNegative(value: Double): Boolean = value < 0 || (value == 0.0 && 1 / value < 0)

internal actual fun javaDoubleString(value: Double): String {
    if (value.isNaN()) return "NaN"
    if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
    val sign = if (isNegative(value)) "-" else ""
    if (value == 0.0) return sign + "0.0"
    val (digits, exponent) = shortestDigits(value)
    val abs = kotlin.math.abs(value)
    if (abs >= 1e-3 && abs < 1e7) {
        val plain = plainDigits(digits, exponent)
        return sign + if (plain.contains('.')) plain else "$plain.0"
    }
    val fraction = digits.substring(1).ifEmpty { "0" }
    return sign + digits[0] + "." + fraction + "E" + exponent
}

private fun plainDigits(digits: String, exponent: Int): String = when {
    exponent >= digits.length - 1 -> digits + "0".repeat(exponent - digits.length + 1)
    exponent >= 0 -> digits.substring(0, exponent + 1) + "." + digits.substring(exponent + 1)
    else -> "0." + "0".repeat(-exponent - 1) + digits
}

internal actual fun javaPlainDouble(value: Double): String {
    if (value.isNaN()) return "NaN"
    val sign = if (isNegative(value)) "-" else ""
    if (value.isInfinite()) return sign + Char(0x221E)
    if (value == 0.0) return sign + "0"
    val (digits, exponent) = shortestDigits(value)
    return sign + plainDigits(digits, exponent)
}
