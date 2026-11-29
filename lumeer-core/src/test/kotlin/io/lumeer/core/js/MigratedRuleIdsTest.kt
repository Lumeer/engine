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
package io.lumeer.core.js

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MigratedRuleIdsTest {

    @Test
    fun findsUnsafeIds() {
        assertThat(MigratedRuleIds.isUnsafe("1609919287010:0.04789023169553741")).isTrue()
        assertThat(MigratedRuleIds.isUnsafe("a.b")).isTrue()
        assertThat(MigratedRuleIds.isUnsafe("\$a")).isTrue()
        assertThat(MigratedRuleIds.isUnsafe("a:b")).isTrue()
        assertThat(MigratedRuleIds.isUnsafe("65f1c0a2b3d4e5f6a7b8c9d0")).isFalse()
        assertThat(MigratedRuleIds.isUnsafe("Zapier rule-1_2")).isFalse()
    }

    @Test
    fun replacesUnsafeCharacters() {
        val id = MigratedRuleIds.safeId("1609919287010:0.04789023169553741", emptySet())
        assertThat(id).isEqualTo("1609919287010_0_04789023169553741")
        assertThat(MigratedRuleIds.isUnsafe(id)).isFalse()
        assertThat(MigratedRuleIds.safeId("\$a.b:c", emptySet())).isEqualTo("_a_b_c")
    }

    @Test
    fun avoidsTakenIds() {
        assertThat(MigratedRuleIds.safeId("a.b", setOf("a_b"))).isEqualTo("a_b_1")
        assertThat(MigratedRuleIds.safeId("a.b", setOf("a_b", "a_b_1"))).isEqualTo("a_b_2")
    }
}
