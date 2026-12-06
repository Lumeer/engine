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

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneId

/**
 * Replays constraint-vectors.json.gz (see [ConstraintVectors]): every call must give the recorded value with the same
 * Java type; a recorded error must throw (the exception class is only reported). The date converters use the server
 * zone, so the test fails outside the recorded zone; lumeer-core/pom.xml runs it in its own JVM in that zone.
 *
 * CONSTRAINT_VECTORS_OUT=/path/constraint-vectors.json.gz records the vectors from the current implementation instead.
 */
class ConstraintVectorsTest {

    @Test
    fun record() {
        val out = System.getenv("CONSTRAINT_VECTORS_OUT")
        assumeTrue(out != null)
        assertThat(ZoneId.systemDefault().rules).isEqualTo(ZoneId.of(ConstraintVectors.ZONE).rules)
        val cases = ConstraintVectors.cases()
        cases.forEach { it["out"] = ConstraintVectors.run(it) }
        ConstraintVectors.write(File(out), cases)
        println("recorded ${cases.size} cases to $out")
    }

    @Test
    fun replay() {
        assumeTrue(System.getenv("CONSTRAINT_VECTORS_OUT") == null)
        val cases = ConstraintVectors.read(javaClass.getResourceAsStream("/constraint-vectors.json.gz")!!)
        // the date conversions depend on the server time zone (read once), so the vectors only hold in the recorded zone;
        // lumeer-core/pom.xml runs this test with -Duser.timezone=Europe/Prague
        assertThat(ZoneId.systemDefault().rules)
            .describedAs("constraint vectors must run in the zone they were recorded in (-Duser.timezone=${ConstraintVectors.ZONE})")
            .isEqualTo(ZoneId.of(ConstraintVectors.ZONE).rules)
        val totals = sortedMapOf<String, IntArray>()
        val failures = mutableListOf<String>()
        var errorClassDifferences = 0
        for (case in cases) {
            val kind = case["kind"] as String
            val expected = case["out"]
            val actual = try {
                ConstraintVectors.run(case)
            } catch (e: Throwable) {
                mapOf("crash" to e.toString())
            }
            val total = totals.getOrPut(kind) { IntArray(2) }
            total[1]++
            when {
                same(expected, actual) -> total[0]++
                sameExceptErrorClass(expected, actual) -> {
                    total[0]++
                    errorClassDifferences++
                }
                else -> if (failures.size < 60) failures += "${case.filterKeys { it != "out" }}\n  expected $expected\n  actual   $actual"
            }
        }
        totals.forEach { (kind, total) -> println("constraint vectors $kind: ${total[0]} / ${total[1]}") }
        println("constraint vectors: $errorClassDifferences errors with another exception class")
        failures.forEach { println(it) }
        assertThat(totals.values.sumOf { it[1] - it[0] }).describedAs("constraint vector failures").isZero()
    }

    private fun same(expected: Any?, actual: Any?): Boolean = expected == actual

    /** an error recorded as {"err": class} matches any error */
    private fun sameExceptErrorClass(expected: Any?, actual: Any?): Boolean = when {
        expected is Map<*, *> && actual is Map<*, *> && expected.keys == setOf("err") && actual.keys == setOf("err") -> true
        expected is Map<*, *> && actual is Map<*, *> && expected.keys == setOf("initErr") && actual.keys == setOf("initErr") -> true
        expected is List<*> && actual is List<*> -> expected.size == actual.size && expected.indices.all { same(expected[it], actual[it]) || sameExceptErrorClass(expected[it], actual[it]) }
        else -> false
    }
}
