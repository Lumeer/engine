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

import org.graalvm.polyglot.Engine
import org.graalvm.polyglot.SandboxPolicy
import java.io.OutputStream

class JsEngineFactory {

    companion object {
        private val engine = Engine
            .newBuilder("js")
            .sandbox(SandboxPolicy.CONSTRAINED) // GraalVM rejects any context that would reopen host access
            .out(OutputStream.nullOutputStream())
            .err(OutputStream.nullOutputStream())
            .option("engine.WarnInterpreterOnly","false")
            .build()

        @JvmStatic
        fun getEngine() = engine
    }
}