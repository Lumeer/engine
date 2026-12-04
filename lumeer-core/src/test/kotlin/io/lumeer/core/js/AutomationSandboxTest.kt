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

import io.lumeer.api.model.Document
import io.lumeer.api.model.LinkInstance
import io.lumeer.core.task.executor.bridge.DocumentBridge
import io.lumeer.core.task.executor.bridge.LinkBridge
import io.lumeer.core.task.executor.bridge.LumeerBridge
import io.lumeer.engine.api.data.DataDocument
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.PolyglotException
import org.junit.jupiter.api.Test

/** Automation code is untrusted: it reaches the lumeer bridge API and nothing else of the host. */
class AutomationSandboxTest {

    private fun bridge(): Any {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, LumeerBridge::class.java)
    }

    /** A context like JsExecutor builds: the bridge in the polyglot bindings, a record in the js bindings. */
    private fun context(): Context = AutomationContexts.automation().apply {
        polyglotBindings.putMember("lumeer", bridge())
        val data = DataDocument().append("a1", "Task 1").append("a2", 5L).append("a3", listOf("red", "blue")).append("a5", java.util.Date(0)).append("a10", DataDocument().append("k", "v"))
        getBindings("js").putMember("thisDocument", DocumentBridge(Document(data)))
        getBindings("js").putMember("thisLink", LinkBridge(LinkInstance("lt1", listOf("d1", "d2")).apply { setData(DataDocument().append("w", 7L)) }))
        getBindings("js").putMember("records", listOf(DocumentBridge(Document(DataDocument().append("a1", "R1"))), DocumentBridge(Document(DataDocument().append("a1", "R2")))))
    }

    private fun Context.run(code: String) = eval("js", "var lumeer = Polyglot.import('lumeer');\n$code")

    @Test
    fun bridgeApiIsReachable() {
        context().use { context ->
            assertThat(context.run("lumeer.escapeHtml('<b>')").asString()).isEqualTo("&lt;b&gt;")
            assertThat(context.run("lumeer.getListSize(['a', 'b', 'c'])").asInt()).isEqualTo(3)
        }
    }

    @Test
    fun templateReplacementsAreFilledIn() {
        context().use { context ->
            assertThat(context.run("lumeer.formatTemplate('Task \${name} for \${who}, \${count}x\${empty}', ['name::' + String(lumeer.getDocumentAttribute(thisDocument, 'a1')), 'who::' + String(lumeer.getDocumentAttribute(thisDocument, 'a3')), 'count::' + String(lumeer.getDocumentAttribute(thisDocument, 'a2')), 'empty::'], '::')").asString())
                .isEqualTo("Task Task 1 for [red, blue], 5x")
            assertThat(context.run("lumeer.formatTemplate('A \${x} B', 'x::1', '::')").asString()).isEqualTo("A 1 B")
        }
    }

    @Test
    fun javaClassesAreNotReachable() {
        context().use { context ->
            assertThatThrownBy { context.run("Java.type('java.lang.Runtime').getRuntime().exec('id')") }.isInstanceOf(PolyglotException::class.java)
            assertThatThrownBy { context.run("Java.type('java.io.File')") }.isInstanceOf(PolyglotException::class.java)
            assertThatThrownBy { context.run("Packages.java.lang.Runtime.getRuntime().exec('id')") }.isInstanceOf(PolyglotException::class.java)
            assertThatThrownBy { context.run("Packages.java.lang.System.exit(1)") }.isInstanceOf(PolyglotException::class.java)
        }
    }

    @Test
    fun hostInternalsAreNotReachable() {
        context().use { context ->
            for (member in listOf("getOperations", "setOperations", "setCause", "getCause", "setDryRun", "commitDryRunOperations", "getAutomationTimeout", "getClass", "wait", "hashCode")) {
                assertThat(context.run("typeof lumeer.$member").asString()).describedAs("lumeer.$member").isEqualTo("undefined")
            }
            assertThat(context.run("typeof thisDocument.getDocument").asString()).isEqualTo("undefined")
            assertThat(context.run("typeof thisDocument.getClass").asString()).isEqualTo("undefined")
        }
    }

    /** The single record and array forms of the same bridge method must both resolve (one Value parameter, no overloads). */
    @Test
    fun singleAndArrayFormsOfBridgeCalls() {
        context().use { context ->
            assertThat(context.run("lumeer.getDocumentAttribute(thisDocument, 'a1')").asString()).isEqualTo("Task 1")
            assertThat(context.run("lumeer.getDocumentAttribute(thisDocument, 'a2')").asLong()).isEqualTo(5L)
            assertThat(context.run("lumeer.getDocumentAttribute([thisDocument, thisDocument], 'a1').join('|')").asString()).isEqualTo("Task 1|Task 1")
            assertThat(context.run("lumeer.getDocumentAttribute(records, 'a1').join('|')").asString()).isEqualTo("R1|R2")
            assertThat(context.run("lumeer.getDocumentAttribute([], 'a1').length").asInt()).isEqualTo(0)
            assertThat(context.run("lumeer.getLinkAttribute(thisLink, 'w')").asLong()).isEqualTo(7L)
            assertThat(context.run("lumeer.getLinkAttribute([thisLink], 'w')[0]").asLong()).isEqualTo(7L)
            assertThat(context.run("lumeer.getViewName('')").asString()).isEqualTo("")
            assertThat(context.run("lumeer.getViewName([])").asString()).isEqualTo("")
            assertThat(context.run("lumeer.getListSize(records)").asInt()).isEqualTo(2)
            assertThat(context.run("lumeer.getListSize(null)").asInt()).isEqualTo(0)
            assertThatThrownBy { context.run("lumeer.getListSize('abc')") }.isInstanceOf(PolyglotException::class.java)
            assertThatThrownBy { context.run("lumeer.getDocumentAttribute(null, 'a1')") }.isInstanceOf(PolyglotException::class.java)
        }
    }

    /** String(value) and value + '' keep the Java text of attribute values, as stored automations produced it. */
    @Test
    fun hostValuesKeepTheirJavaText() {
        context().use { context ->
            assertThat(context.run("String(lumeer.getDocumentAttribute(thisDocument, 'a3'))").asString()).isEqualTo("[red, blue]")
            assertThat(context.run("'' + lumeer.getDocumentAttribute(thisDocument, 'a3')").asString()).isEqualTo("[red, blue]")
            assertThat(context.run("String(lumeer.getDocumentAttribute(thisDocument, 'a5'))").asString()).isEqualTo(java.util.Date(0).toString())
            assertThat(context.run("String(lumeer.getDocumentAttribute(thisDocument, 'a10'))").asString()).isEqualTo(DataDocument().append("k", "v").toString())
        }
    }

    /** What Blockly generates on lists the bridge returns: for-in loops with indexes, Array methods, Array.isArray. */
    @Test
    fun generatedListCodeWorksOnHostLists() {
        context().use { context ->
            assertThat(context.run("var s = ''; for (var r_index in records) { s += r_index + lumeer.getDocumentAttribute(records[r_index], 'a1'); } s").asString()).isEqualTo("0R11R2")
            assertThat(context.run("Array.isArray(records) && records.length === 2 && records.slice(1).length === 1 && records.indexOf(records[1]) === 1").asBoolean()).isTrue
            assertThat(context.run("lumeer.getDocumentAttribute(thisDocument, 'a3').join(',')").asString()).isEqualTo("red,blue")
            assertThat(context.run("lumeer.getDocumentAttribute(thisDocument, 'missing') == null").asBoolean()).isTrue
            assertThat(context.run("new Date(lumeer.getDocumentAttribute(thisDocument, 'a5')).getTime()").asLong()).isEqualTo(0L)
        }
    }

    /** Host values returned to scripts expose no reflection either. */
    @Test
    fun returnedHostValuesExposeNoReflection() {
        context().use { context ->
            for (expression in listOf("records", "lumeer.getDocumentAttribute(thisDocument, 'a3')", "lumeer.getDocumentAttribute(thisDocument, 'a5')", "lumeer.getDocumentAttribute(thisDocument, 'a10')", "thisLink")) {
                assertThat(context.run("typeof ($expression).getClass").asString()).describedAs(expression).isEqualTo("undefined")
            }
        }
    }
}
