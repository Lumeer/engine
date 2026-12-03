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

import io.lumeer.core.task.executor.bridge.LumeerBridge
import io.lumeer.core.util.DateFormats
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Replays the automation parity vectors (inputs and results of moment 2.31, numbro 2.5 and he 2.0 in GraalVM,
 * see AutomationParityVectors) through the Kotlin functions, and checks the lumeer bridge methods the scripts call.
 */
class AutomationParityTest {

    private val cases: List<AutomationParityVectors.Case> by lazy {
        AutomationParityVectors.read(javaClass.getResourceAsStream("/automation-parity-vectors.json.gz")!!)
    }

    @Test
    fun replayVectors() {
        val failures = mutableListOf<String>()
        for ((key, group) in cases.groupBy { it.zone to (it.now ?: 0L) }) {
            AutomationParityVectors.Environment(key.first, key.second).use { env ->
                for (case in group) {
                    val actual = AutomationParityVectors.replay(case, env)
                    if (actual != case.expected) failures.add("$case actual=[$actual]")
                }
            }
        }
        println("Automation parity vectors: ${cases.size} cases, ${failures.size} failures " + cases.groupingBy { it.kind }.eachCount())
        assertThat(failures).describedAs(failures.take(20).joinToString("\n")).isEmpty()
    }

    private fun bridge(): Any {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, LumeerBridge::class.java)
    }

    /** The code the blocks generate, through the real LumeerBridge, gives the same as the Kotlin functions (server zone). */
    @Test
    fun bridgeMatchesFunctions() {
        val kinds = setOf("change", "shift", "format", "currency", "escape", "unescape")
        val sample = cases.filter { it.kind in kinds && it.args.none { a -> a.js == "undefined" || a.js == "[]" || a.js == "({})" } }.filterIndexed { i, _ -> i % 5 == 0 }
        val failures = mutableListOf<String>()
        val now = System.currentTimeMillis()
        AutomationParityVectors.Environment(null, now).use { env ->
            AutomationContexts.builder().build().use { context ->
                context.getBindings("js").putMember("lumeer", bridge())
                for (case in sample) {
                    val args = case.args.map { it.create(context) }
                    val code = when (case.kind) {
                        "change" -> "new Date(lumeer.changeDate(a[0], '${case.op}', (a[1]), '${case.unit}')).getTime()"
                        "shift" -> "new Date(lumeer.shiftDate(a[0], '${case.op}', '${case.unit}')).getTime()"
                        "format" -> "lumeer.formatDate(a[0], a[1], a[2])"
                        "currency" -> "lumeer.formatCurrency('${case.op}', ${case.unit}, a[0])"
                        "escape" -> "lumeer.escapeHtml(a[0])"
                        else -> "lumeer.unescapeHtml(a[0])"
                    }
                    val viaBridge = try {
                        val result = context.eval("js", "(function (a) { return $code; })").execute(args)
                        if (result.isNumber) AutomationParityVectors.format(result.asDouble()) else result.asString()
                    } catch (e: Exception) {
                        "ERROR"
                    }
                    val direct = AutomationParityVectors.replay(case.copy(zone = null), env)
                    if (viaBridge != direct) failures.add("$case bridge=[$viaBridge] kotlin=[$direct]")
                }
            }
        }
        println("Automation bridge: ${sample.size} cases, ${failures.size} failures")
        assertThat(failures).describedAs(failures.take(20).joinToString("\n")).isEmpty()
    }

    /** The Java API of the converters and e-mails: null instead of an error or an invalid date. */
    @Test
    fun javaFunctions() {
        val time = 1795689000000L
        assertThat(DateFormats.format(time, "D. MMMM YYYY", "cs", true)).isEqualTo("26. listopadu 2026")
        assertThat(DateFormats.format(time, "YYYY. MMMM D.", "hu-HU", true)).isEqualTo("2026. november 26.")
        assertThat(DateFormats.format(time, "", "en", true)).isEqualTo("2026-11-26T10:30:00Z")
        assertThat(DateFormats.format(time, "LL", "de", true)).isEqualTo("26. November 2026")
        assertThat(DateFormats.parse("26. listopadu 2026 10:10", "D. MMMM YYYY H:mm", "cs", true) as Long?).isEqualTo(1795687800000L)
        assertThat(DateFormats.parse("abc", "DD.MM.YYYY", "cs", true) as Long?).isNull()
        assertThat(DateFormats.parse(null, null, null, true) as Long?).isNull()
    }
}
