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

import io.lumeer.datafilters.automation.AutomationDates
import io.lumeer.datafilters.datavalue.BOOLEAN_TRUE_VALUES
import io.lumeer.datafilters.datavalue.VALID_DATA_COLORS
import io.lumeer.datafilters.model.ConstraintType

/*
 * Conversion of stored values when the constraint of an attribute changes (the former Java ConstraintConverterFactory
 * and its converters). The JVM layer (ConversionFacade) runs the converter over the stored documents and patches the
 * values it returns. The logic is the one the engine always had, including its quirks (see the comments); the only
 * difference is that a converter does not keep the translations of attributes converted before it in the same request.
 */

/** The constraint of an attribute: its type name (null for a constraint without type) and config */
class ConversionConstraint(val type: String?, val config: Any?)

class ConversionAttribute(val id: String?, val constraint: ConversionConstraint?) {
    val hasConfig: Boolean get() = constraint?.config != null

    /** the constraint type, "None" without a constraint; null for a constraint without type */
    val typeOrNone: String? get() = if (constraint == null) NONE else constraint.type

    @Suppress("UNCHECKED_CAST")
    val config: Map<String, Any?> get() = constraint!!.config as Map<String, Any?>
}

/** The stored data of a document or link instance */
interface ConversionDocument {
    fun containsKey(attributeId: String?): Boolean
    fun get(attributeId: String?): Any?
}

/** The new value of an attribute */
class ConversionPatch(val attributeId: String?, val value: Any?)

/**
 * What the converters need from the platform
 *
 * @param storage the value storage of the server locale (dates, percentages, number strings); null when there is none
 *   (its use throws)
 * @param dates moment-like parsing and formatting of dates (with the platform's Date.parse)
 * @param durationUnits duration unit letters (w, d, h, m, s) translated to the user's language
 */
class ConversionPlatform(
    private val storage: ValueStorage?,
    private val dates: AutomationDates,
    private val durationUnits: (userLocale: String?) -> Map<String, String>,
) {
    private fun storage(): ValueStorage = storage ?: throw IllegalStateException("No locale was set in ConstraintManager. Please use function setLocale() so it can encode correctly.")

    internal fun dateMillis(value: Any): Long? = storage().dateMillis(value)

    internal fun newDate(epochMillis: Long): Any? = storage().newDate(epochMillis)

    /** moment(date, format, locale) (utc: moment.utc), null when invalid or on an error */
    internal fun parseDate(date: String, format: String, locale: String?, utc: Boolean): Long? = try {
        dates.parseDate(date, format, locale, utc).takeUnless { it.isNaN() }?.toLong()
    } catch (e: Exception) {
        null
    }

    /** moment(time).locale(locale).format(format) (utc: moment.utc), null on an error */
    internal fun formatDate(epochMillis: Long, format: String, locale: String?, utc: Boolean): String? = try {
        dates.formatDate(epochMillis.toDouble(), format, locale, utc)
    } catch (e: Exception) {
        null
    }

    /** the value encoded for a Percentage constraint (ConstraintManager.encode) */
    internal fun encodePercentage(value: Any?, constraint: ConversionConstraint?): Any? = storage().encodeValue(value, constraint != null, constraint?.type, false)

    /** whether the text is stored as a number (ConstraintManager.isNumber) */
    internal fun isNumber(text: String): Boolean = storage().isNumber(text)

    internal fun durationUnits(userLocale: String?): Map<String, String> = durationUnits.invoke(userLocale)
}

private val NONE = ConstraintType.Unknown.value
private val SELECT = ConstraintType.Select.value
private val USER = ConstraintType.User.value
private val DURATION = ConstraintType.Duration.value
private val DATE_TIME = ConstraintType.DateTime.value
private val FILE_ATTACHMENT = ConstraintType.Files.value

/** Strings converted to booleans when an attribute becomes a Boolean */
internal val BOOLEAN_STORAGE_VALUES: Map<String, Boolean> = LinkedHashMap<String, Boolean>().apply {
    BOOLEAN_TRUE_VALUES.forEach { put(it, true) }
    put("1", true)
    put("false", false)
    put("0", false)
}

/** Converter of stored values from one attribute constraint to another */
abstract class AttributeConverter internal constructor(protected val from: ConversionAttribute, protected val to: ConversionAttribute) {
    /** the new value of the attribute in the document, null to keep it */
    abstract fun convert(document: ConversionDocument): ConversionPatch?

    companion object {
        private class Registration(val from: Set<String>?, val to: Set<String>?, val create: (ConversionAttribute, ConversionAttribute) -> AttributeConverter)

        /** null = any type (a HashSet of all types, which does not contain null) */
        private val registrations = listOf(
            Registration(setOf(NONE, SELECT), setOf(SELECT)) { f, t -> SelectConverter(f, t) },
            Registration(setOf(SELECT), setOf(NONE)) { f, t -> SelectToNoneConverter(f, t) },
            Registration(setOf(NONE), setOf(ConstraintType.Color.value)) { f, t -> TableConverter(f, t, VALID_DATA_COLORS) },
            Registration(setOf(NONE), setOf(DURATION)) { f, t -> NoneToDurationConverter(f, t) },
            Registration(setOf(DURATION), setOf(NONE)) { f, t -> DurationToNoneConverter(f, t) },
            Registration(setOf(NONE), setOf(DATE_TIME)) { f, t -> NoneToDateConverter(f, t) },
            Registration(setOf(DATE_TIME), setOf(NONE)) { f, t -> DateToNoneConverter(f, t) },
            Registration(setOf(NONE), setOf(ConstraintType.Percentage.value)) { f, t -> NoneToPercentageConverter(f, t) },
            Registration(setOf(NONE), setOf(ConstraintType.Boolean.value)) { f, t -> TableConverter(f, t, BOOLEAN_STORAGE_VALUES) },
            Registration(null, setOf(FILE_ATTACHMENT)) { f, t -> FilesConverter(f, t) },
            Registration(setOf(FILE_ATTACHMENT), null) { f, t -> FilesConverter(f, t) },
            Registration(setOf(USER), setOf(NONE)) { f, t -> UserToNoneConverter(f, t) },
            Registration(setOf(NONE), setOf(USER)) { f, t -> NoneToUserConverter(f, t) },
        )

        /** Set.of(...).contains(null) of Java throws, the set of all types does not contain null */
        private fun contains(types: Set<String>?, type: String?): Boolean = when {
            types == null -> type != null
            type == null -> throw NullPointerException()
            else -> type in types
        }

        /**
         * The converter of values from [from] to [to], null when the values are not converted. Throws (like the Java
         * converters did) when the constraint config is not what the converter expects.
         */
        fun create(from: ConversionAttribute, to: ConversionAttribute, userLocale: String?, platform: ConversionPlatform): AttributeConverter? {
            val fromType = from.typeOrNone
            val toType = to.typeOrNone
            val registration = registrations.firstOrNull { contains(it.from, fromType) && contains(it.to, toType) } ?: return null
            return registration.create(from, to).also { it.init(userLocale, platform) }
        }
    }

    protected lateinit var platform: ConversionPlatform
    protected var userLocale: String? = null

    internal open fun init(userLocale: String?, platform: ConversionPlatform) {
        this.userLocale = userLocale
        this.platform = platform
    }

    protected fun patch(value: Any?) = ConversionPatch(to.id, value)
}

/** Translations of values by a table, of lists to joined strings and of comma separated strings to lists */
internal open class TranslatingConverter(from: ConversionAttribute, to: ConversionAttribute) : AttributeConverter(from, to) {
    protected val translations = HashMap<String, Any?>()
    protected var ignoreMissing = false
    protected var translateFromArray = false
    protected var translateToArray = false

    override fun convert(document: ConversionDocument): ConversionPatch? {
        if (translations.isNotEmpty() || translateFromArray || translateToArray) {
            if (document.containsKey(to.id)) {
                val originalValue = document.get(from.id)
                if (originalValue != null) {
                    return translateArray(originalValue) ?: translate(originalValue)
                }
            }
        }
        return null
    }

    private fun lookup(key: String, default: Any?): Any? = if (translations.containsKey(key)) translations[key] else default

    private fun translateArray(originalValue: Any): ConversionPatch? {
        if (translateFromArray && originalValue is List<*>) {
            return patch(originalValue.joinToString(", ") { value -> lookup(value!!.toString(), value.toString())!!.toString() })
        } else if (translateToArray && originalValue is String) {
            return patch(javaSplit(originalValue, ',').map { javaTrim(it) }.map { lookup(it, it) }.toMutableList())
        }
        return null
    }

    private fun translate(originalValue: Any): ConversionPatch? {
        if (translations.isNotEmpty()) {
            val text = originalValue.toString()
            val newValue = lookup(text, if (ignoreMissing) originalValue else "")!!
            if (newValue != text) {
                return patch(newValue)
            }
        }
        return null
    }
}

/** None or Select to Select: option display values to option values, comma separated strings to lists (multi) */
internal class SelectConverter(from: ConversionAttribute, to: ConversionAttribute) : TranslatingConverter(from, to) {
    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        ignoreMissing = true
        if (to.hasConfig) {
            val config = to.config
            translateToArray = (from.constraint == null || from.constraint.type == null || from.constraint.type == NONE) &&
                (config["multi"] ?: false) as Boolean
            if (optionsDiffer()) {
                options(config)?.forEach { option ->
                    val displayValue = (option as Map<*, *>)["displayValue"]
                    if (displayValue != null && displayValue != "") {
                        translations[displayValue.toString()] = option["value"]
                    }
                }
            }
        }
    }

    /** whether the options of the new constraint differ from the old ones; true too when the attribute had no (typed) constraint or config before */
    private fun optionsDiffer(): Boolean {
        val fromConstraint = from.constraint
        if (fromConstraint == null || fromConstraint.type!! == NONE || fromConstraint.config == null) {
            return true
        }
        return options(to.config) != options(from.config)
    }

    private fun options(config: Map<String, Any?>): List<*>? = config["options"] as List<*>?
}

/** Select to None: option values to display values, lists joined */
internal class SelectToNoneConverter(from: ConversionAttribute, to: ConversionAttribute) : TranslatingConverter(from, to) {
    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        if (from.hasConfig) {
            translateFromArray = true
            (from.config["options"] as List<*>?)?.forEach { option ->
                val displayValue = (option as Map<*, *>)["displayValue"]
                if (displayValue != null && displayValue != "") {
                    translations[option["value"]!!.toString()] = displayValue.toString()
                }
            }
        }
    }
}

/** Values found in a table are translated (colors, booleans), others kept; only for a constraint with config */
internal class TableConverter(from: ConversionAttribute, to: ConversionAttribute, private val table: Map<String, Any>) : TranslatingConverter(from, to) {
    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        ignoreMissing = true
        if (to.hasConfig) translations.putAll(table)
    }
}

/** To and from files: every value is cleared (the value "xxx" too, as before) */
internal class FilesConverter(from: ConversionAttribute, to: ConversionAttribute) : TranslatingConverter(from, to) {
    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        ignoreMissing = false
        translations["xxx"] = "" // at least one value is needed to make the converter work
    }
}

/** User to None: lists of users joined */
internal class UserToNoneConverter(from: ConversionAttribute, to: ConversionAttribute) : TranslatingConverter(from, to) {
    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        if (from.hasConfig) translateFromArray = true
    }
}

/** None to User: comma separated strings to lists for multi user attributes */
internal class NoneToUserConverter(from: ConversionAttribute, to: ConversionAttribute) : TranslatingConverter(from, to) {
    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        val constraint = to.constraint
        translateToArray = to.hasConfig && (constraint!!.type == SELECT || constraint.type == USER) && (to.config["multi"] ?: false) as Boolean
    }
}

internal class NoneToPercentageConverter(from: ConversionAttribute, to: ConversionAttribute) : AttributeConverter(from, to) {
    override fun convert(document: ConversionDocument): ConversionPatch? {
        if (document.containsKey(to.id)) {
            val originalValue = document.get(from.id)
            val newValue = platform.encodePercentage(originalValue, to.constraint)
            if (newValue != null && newValue != originalValue) {
                return patch(newValue)
            }
        }
        return null
    }
}

/** Duration units: milliseconds of a week, day, hour, minute and second by the config type (Work, Classic, Custom) */
internal abstract class DurationConverter(from: ConversionAttribute, to: ConversionAttribute) : AttributeConverter(from, to) {
    protected lateinit var unitNames: Map<String, String>

    /** translated unit name to milliseconds (null without config), in the order w, d, h, m, s */
    protected var conversions: List<Pair<String?, Int>>? = null

    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        unitNames = platform.durationUnits(userLocale)
        if (to.hasConfig || from.hasConfig) {
            val attribute = if (to.hasConfig && to.constraint!!.type == DURATION) to else from
            val config = attribute.config
            val durationType = config["type"]!!.toString()
            var week = 0
            var day = 0
            var hour = 0
            var minute = 0
            var second = 0
            if (durationType.equals("Custom", ignoreCase = true)) {
                val units = config["conversions"] as Map<*, *>
                second = units["s"] as Int
                minute = units["m"] as Int * second
                hour = units["h"] as Int * minute
                day = units["d"] as Int * hour
                week = units["w"] as Int * day
            } else if (durationType.equals("Classic", ignoreCase = true)) {
                second = 1000
                minute = 60 * second
                hour = 60 * minute
                day = 24 * hour
                week = 7 * day
            } else if (durationType.equals("Work", ignoreCase = true)) {
                second = 1000
                minute = 60 * second
                hour = 60 * minute
                day = 8 * hour
                week = 5 * day
            }
            val names = listOf("w", "d", "h", "m", "s").map { unitNames[it] ?: throw NullPointerException() }
            if (names.toSet().size != names.size) throw IllegalArgumentException("duplicate unit") // Map.of
            conversions = names.zip(listOf(week, day, hour, minute, second))
        }
    }
}

/** "1w2d3h" to milliseconds (units in the user's language) */
internal class NoneToDurationConverter(from: ConversionAttribute, to: ConversionAttribute) : DurationConverter(from, to) {
    /** built on the first conversion: a unit letter that is a regex metacharacter throws only then */
    private val unitPatterns by lazy { conversions!!.map { (unit, millis) -> Regex("[0-9]+$unit") to millis } }

    override fun convert(document: ConversionDocument): ConversionPatch? {
        if (document.containsKey(to.id)) {
            val originalValue = document.get(from.id)
            if (originalValue != null) {
                if (originalValue is Number) return null
                val text = originalValue.toString()
                if (platform.isNumber(text)) return null
                var total = 0L
                unitPatterns.forEach { (pattern, millis) ->
                    pattern.findAll(text).forEach { match ->
                        // the unit is expected to be one character long
                        val number = text.substring(match.range.first, match.range.last)
                        number.toLongOrNull()?.let { total += it * millis }
                    }
                }
                if (originalValue != total.toString()) {
                    return patch(total)
                }
            }
        }
        return null
    }
}

/** Milliseconds to "1w2d3h" (the unit letters are looked up twice, so translated units can print as "null") */
internal class DurationToNoneConverter(from: ConversionAttribute, to: ConversionAttribute) : DurationConverter(from, to) {
    private val sortedConversions by lazy { conversions!!.sortedWith { a, b -> b.second - a.second } }

    override fun convert(document: ConversionDocument): ConversionPatch? {
        if (document.containsKey(to.id)) {
            val originalValue = document.get(from.id)
            if (originalValue != null) {
                if (originalValue !is Number) return null
                var rest = originalValue.toLong()
                val result = StringBuilder()
                for ((unit, millis) in sortedConversions) {
                    val count = rest / millis
                    rest %= millis
                    if (count > 0) {
                        result.append(count).append(unitNames[unit])
                    }
                }
                return patch(result.toString())
            }
        }
        return null
    }
}

/** Date format of the DateTime constraint: format, user locale, UTC */
internal abstract class DateConverter(from: ConversionAttribute, to: ConversionAttribute) : AttributeConverter(from, to) {
    protected var format: String? = null
    protected var utc = false

    override fun init(userLocale: String?, platform: ConversionPlatform) {
        super.init(userLocale, platform)
        if (to.hasConfig || from.hasConfig) {
            val attribute = if (to.hasConfig && to.constraint!!.type == DATE_TIME) to else from
            val config = attribute.config
            val format = config["format"]!!.toString()
            if (format.isNotEmpty()) this.format = format
            utc = config["asUtc"]?.toString().equals("true", ignoreCase = true)
        }
    }
}

/** Strings in the date format to dates; numbers and number strings are kept */
internal class NoneToDateConverter(from: ConversionAttribute, to: ConversionAttribute) : DateConverter(from, to) {
    override fun convert(document: ConversionDocument): ConversionPatch? {
        val format = format
        if (format != null && document.containsKey(to.id)) {
            val originalValue = document.get(from.id)
            if (originalValue != null) {
                if (originalValue is Number) return null
                val text = originalValue.toString()
                if (platform.isNumber(text)) return null
                return try {
                    platform.parseDate(text, format, userLocale, utc)?.let { patch(platform.newDate(it)) }
                } catch (e: RuntimeException) {
                    null
                }
            }
        }
        return null
    }
}

/** Dates (and numbers as epoch millis) to strings in the date format */
internal class DateToNoneConverter(from: ConversionAttribute, to: ConversionAttribute) : DateConverter(from, to) {
    override fun convert(document: ConversionDocument): ConversionPatch? {
        val format = format
        if (format != null && document.containsKey(to.id)) {
            val originalValue = document.get(from.id)
            if (originalValue != null) {
                val time = if (originalValue is Number) originalValue.toLong() else platform.dateMillis(originalValue) ?: return null
                return try {
                    patch(platform.formatDate(time, format, userLocale, utc))
                } catch (e: RuntimeException) {
                    null
                }
            }
        }
        return null
    }
}