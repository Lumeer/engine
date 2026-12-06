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
package io.lumeer.core.constraint

import com.mongodb.client.model.geojson.NamedCoordinateReferenceSystem
import com.mongodb.client.model.geojson.Point
import com.mongodb.client.model.geojson.Position
import io.lumeer.api.model.Attribute
import io.lumeer.api.model.Language
import io.lumeer.core.facade.translate.TranslationManager
import io.lumeer.core.js.ScriptDateParser
import io.lumeer.datafilters.automation.AutomationDates
import io.lumeer.datafilters.storage.AttributeConverter
import io.lumeer.datafilters.storage.ConversionAttribute
import io.lumeer.datafilters.storage.ConversionConstraint
import io.lumeer.datafilters.storage.ConversionDocument
import io.lumeer.datafilters.storage.ConversionPlatform
import io.lumeer.datafilters.storage.StorageInput
import io.lumeer.datafilters.storage.StorageTypes
import io.lumeer.datafilters.storage.StoredValue
import io.lumeer.datafilters.storage.ValueKind
import io.lumeer.datafilters.storage.ValueStorage
import io.lumeer.datafilters.storage.javaNumber
import io.lumeer.datafilters.storage.javaNumberFormat
import io.lumeer.engine.api.data.DataDocument
import java.math.BigDecimal
import java.util.Date
import java.util.Locale

/**
 * Java and BSON types for the storage functions of data-filters (io.lumeer.datafilters.storage), which make all the
 * decisions: values are taken apart into [StorageInput] and results built as Long / Double / BigDecimal, Date and
 * GeoJSON Point.
 */
object ConstraintValues : StorageTypes {

    private val dates = AutomationDates(now = { System.currentTimeMillis() }, jsDateParse = ScriptDateParser::parse)

    @JvmStatic
    fun storage(locale: Locale): ValueStorage = ValueStorage(javaNumberFormat(locale), this)

    override fun read(value: Any?): StorageInput = StorageInput(
        kind = when (value) {
            null -> ValueKind.Null
            is String -> ValueKind.String
            is Long -> ValueKind.Long
            is Double -> ValueKind.Double
            is BigDecimal -> ValueKind.BigDecimal
            is Number -> ValueKind.OtherNumber
            is Boolean -> ValueKind.Boolean
            is Date -> ValueKind.Date
            is Point -> ValueKind.Point
            else -> ValueKind.Other
        },
        value = value,
        epochMillis = (value as? Date)?.time ?: 0,
        pointCoordinates = (value as? Point)?.coordinates?.values,
        document = value as? DataDocument,
    )

    override fun create(stored: StoredValue): Any? = when (stored) {
        StoredValue.Unchanged -> throw IllegalArgumentException("nothing to create")
        is StoredValue.Number -> javaNumber(stored.number)
        is StoredValue.Bool -> stored.value
        is StoredValue.DateTime -> Date(stored.epochMillis)
        is StoredValue.Coordinates -> Point(NamedCoordinateReferenceSystem.EPSG_4326, Position(stored.latitude, stored.longitude))
        is StoredValue.Text -> stored.value
    }

    private fun attribute(attribute: Attribute?) = ConversionAttribute(attribute?.id, attribute?.constraint?.let { ConversionConstraint(it.type?.name, it.config) })

    /** the converter of stored values between the constraints of the attributes, null when values are not converted */
    @JvmStatic
    fun converter(storage: ValueStorage?, userLocale: String?, fromAttribute: Attribute?, toAttribute: Attribute?): ConstraintConverter? {
        val translations = TranslationManager()
        val platform = ConversionPlatform(storage, dates) { translations.translateDurationUnitsMap(Language.fromString(it)) }
        val converter = AttributeConverter.create(attribute(fromAttribute), attribute(toAttribute), userLocale, platform) ?: return null
        return ConstraintConverter { document ->
            converter.convert(object : ConversionDocument {
                override fun containsKey(attributeId: String?): Boolean = document.containsKey(attributeId)
                override fun get(attributeId: String?): Any? = document[attributeId]
            })?.let { DataDocument(it.attributeId, it.value) }
        }
    }
}
