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
package io.lumeer.datafilters.parity

/**
 * The decoded vectors (objects as Map, arrays as List) of the gzipped JSON file in [property] (a system property on the
 * JVM, an environment variable set by Gradle on JS), or of the test resource [resource] on the JVM.
 */
internal expect fun loadVectors(property: String, resource: String): Any?

/** Runs [block] with [zone] as the system time zone (the zone the vectors were generated in). */
internal expect fun <T> withSystemZone(zone: String?, block: () -> T): T
