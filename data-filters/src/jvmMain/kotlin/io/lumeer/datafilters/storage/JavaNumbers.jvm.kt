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

import java.math.BigDecimal
import java.math.BigInteger
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale

internal actual fun javaParseDouble(value: String): Double? = try {
    java.lang.Double.parseDouble(value)
} catch (e: NumberFormatException) {
    null
}
internal actual fun platformIntegerFormat(): JavaNumberFormat = javaNumberFormat(Locale.getDefault(Locale.Category.FORMAT)).integerOnly()

internal actual fun javaDoubleString(value: Double): String = value.toString()

private val plainDigits = ThreadLocal.withInitial {
    DecimalFormat("0", DecimalFormatSymbols.getInstance(Locale.ENGLISH)).apply { maximumFractionDigits = 340 } // DecimalFormat.DOUBLE_FRACTION_DIGITS
}

internal actual fun javaPlainDouble(value: Double): String = plainDigits.get().format(value)

/** the parts of the number instance of the locale (NumberFormat.getNumberInstance) that DecimalFormat.parse uses */
fun javaNumberFormat(locale: Locale): JavaNumberFormat {
    val format = NumberFormat.getNumberInstance(locale) as DecimalFormat
    val symbols = format.decimalFormatSymbols
    return JavaNumberFormat(
        decimalSeparator = symbols.decimalSeparator,
        groupingSeparator = symbols.groupingSeparator,
        groupingUsed = format.isGroupingUsed,
        exponentSeparator = symbols.exponentSeparator,
        minusSign = symbols.minusSign.toString(),
        positivePrefix = format.positivePrefix,
        negativePrefix = format.negativePrefix,
        positiveSuffix = format.positiveSuffix,
        negativeSuffix = format.negativeSuffix,
        nan = symbols.naN,
        infinity = symbols.infinity,
        zeroDigit = symbols.zeroDigit,
    )
}

/** java.lang.Long, Double or java.math.BigDecimal */
fun javaNumber(number: StoredNumber): Number = when (number) {
    is StoredNumber.LongValue -> number.value
    is StoredNumber.DoubleValue -> number.value
    is StoredNumber.DecimalValue -> BigDecimal(BigInteger(number.unscaled), number.scale).let { if (number.negative) it.negate() else it }
}
