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

import io.lumeer.core.task.executor.bridge.DocumentBridge
import io.lumeer.core.task.executor.bridge.LinkBridge
import io.lumeer.engine.api.data.DataDocument
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.PolyglotAccess
import org.graalvm.polyglot.SandboxPolicy
import java.time.ZonedDateTime
import java.util.AbstractCollection
import java.util.AbstractMap
import java.util.Date

/**
 * The only way to build a JavaScript context on the shared engine. Automation code is untrusted: it sees
 * only the methods annotated with [HostAccess.Export] (the lumeer bridge API), cannot look up Java classes,
 * and has no IO, processes, threads, native access or environment. GraalVM requires one host access
 * configuration and sandbox policy for all contexts of a shared engine, so tests use this builder too.
 */
object AutomationContexts {

    /** The toString methods that can produce the text of host values in scripts (CONSTRAINED does not allow access inheritance). */
    private val TO_STRING_CLASSES = listOf(
        Any::class.java, AbstractCollection::class.java, AbstractMap::class.java, Date::class.java,
        ZonedDateTime::class.java, DataDocument::class.java, DocumentBridge::class.java, LinkBridge::class.java
    )

    @JvmField
    val HOST_ACCESS: HostAccess = HostAccess.newBuilder(HostAccess.CONSTRAINED)
        .allowListAccess(true) // List<DocumentBridge> and List<Value> returned by the bridge (they get the JS Array prototype)
        .allowArrayAccess(true) // String[] returned by the bridge
        .allowMapAccess(true) // map values of record attributes
        .allowIterableAccess(true)
        .allowIteratorAccess(true)
        // String(value) and value + '' keep the Java text of attribute values (lists, dates, maps) automations always produced
        .apply { TO_STRING_CLASSES.forEach { allowAccess(it.getMethod("toString")) } }
        .build()

    @JvmStatic
    fun builder(): Context.Builder = Context.newBuilder("js")
        .engine(JsEngineFactory.getEngine())
        .sandbox(SandboxPolicy.CONSTRAINED)
        .allowHostAccess(HOST_ACCESS)
        .allowHostClassLookup { false }
        .allowPolyglotAccess(PolyglotAccess.newBuilder().allowBindingsAccess("js").build()) // Polyglot.import('lumeer')

    /** A context for one automation run (JsExecutor bounds its run time with the automation timeout of the plan). */
    @JvmStatic
    fun automation(): Context = builder().build()
}
