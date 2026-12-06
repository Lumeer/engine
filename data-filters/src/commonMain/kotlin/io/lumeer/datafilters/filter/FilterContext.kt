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
package io.lumeer.datafilters.filter

import io.lumeer.datafilters.date.DateLocale
import io.lumeer.datafilters.date.TimeContext
import io.lumeer.datafilters.model.ConstraintData
import io.lumeer.datafilters.number.NumbroState

/**
 * State of one filter run: constraint data plus the time and numbro settings the original kept globally.
 *
 * [documentsFilter] reproduces the old filters bundle of the engine, which formats dates (fulltexts) with "en".
 * Without it the context follows @lumeer/data-filters 0.8.6 of web-ui, which formats them with the locale of the
 * constraint data.
 */
class FilterContext(val constraintData: ConstraintData?, internal val documentsFilter: Boolean = true) {
    internal val time = TimeContext(constraintData?.timezone, constraintData?.nowMillis)
    internal val numbro = NumbroState(constraintData?.currencyData)

    private val conditionCache = ArrayList<ConditionCacheEntry>()

    private class ConditionCacheEntry(val values: List<*>, val owner: Any, val result: Any?)

    /**
     * The value [compute] gives for the condition values of a filter ([values]) and [owner] (a constraint config), computed
     * once per filter run: the filters and their condition values are the same objects for all documents. The result must
     * not be modified.
     */
    internal fun <T> conditionValues(values: List<*>, owner: Any, compute: () -> T): T {
        for (entry in conditionCache) {
            @Suppress("UNCHECKED_CAST")
            if (entry.values === values && entry.owner === owner) return entry.result as T
        }
        val result = compute()
        if (conditionCache.size < MAX_CACHED_CONDITIONS) conditionCache.add(ConditionCacheEntry(values, owner, result))
        return result
    }

    private companion object {
        const val MAX_CACHED_CONDITIONS = 64
    }

    /** the locale dates are formatted with (fulltexts) */
    internal val dateFormatLocale: DateLocale by lazy(LazyThreadSafetyMode.NONE) {
        if (documentsFilter) DateLocale.En else DateLocale.bundledMomentLocale(constraintData?.locale?.takeIf { it.isNotEmpty() }?.substringBefore('-') ?: "en")
    }
}
