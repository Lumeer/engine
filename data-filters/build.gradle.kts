plugins {
    kotlin("multiplatform") version "2.4.21"
    `maven-publish`
}

group = "io.lumeer"
version = (findProperty("version") as String?)?.takeIf { it != "unspecified" } ?: "1.0-SNAPSHOT"

kotlin {
    jvm {
        compilerOptions {
            // engine devel runs on Java 21
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
        }
    }
    js {
        outputModuleName.set("lumeer-data-filters")
        nodejs {
            testTask {
                // the parity tests replay all their vectors in one test
                useMocha { timeout = "300s" }
            }
        }
        browser {
            testTask {
                // needs a local Chrome; run with -PbrowserTests (jsNodeTest runs the same tests in check)
                enabled = providers.gradleProperty("browserTests").isPresent
                useKarma {
                    useChromeHeadless()
                }
            }
        }
        useEsModules()
        compilerOptions {
            // Kotlin Long as JS BigInt instead of the emulated Long class (dates use Long millis)
            freeCompilerArgs.add("-Xes-long-as-bigint")
        }
        binaries.library()
        generateTypeScriptDefinitions()
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

// kotlin-js-store/yarn.lock is not committed
plugins.withType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin> {
    the<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension>().apply {
        yarnLockMismatchReportProperty.set(org.jetbrains.kotlin.gradle.targets.js.yarn.YarnLockMismatchReport.NONE)
        reportNewYarnLockProperty.set(false)
        yarnLockAutoReplaceProperty.set(true)
    }
}

/*
 * npm package @lumeer/data-filters-kmp for web-ui: the filter functions of @lumeer/data-filters 0.8.6 that web-ui calls
 * (filterDocumentsAndLinksByQuery, filterDocumentsAndLinksDataByQuery). npm/index.mjs re-exports them from the Kotlin ES
 * module of the production library build (copied to kotlin/), npm/index.d.ts declares them, npm/README.md describes them.
 * ./gradlew jsNpmPackage -Pversion=1.2.3 -> build/npm/package (published by hand: cd build/npm/package && npm publish)
 *                                        and build/npm/lumeer-data-filters-kmp-1.2.3.tgz
 */
val npmPackageName = "@lumeer/data-filters-kmp"
val npmPackageVersion: String = version.toString().let { v ->
    // npm needs semver: 1.0-SNAPSHOT -> 1.0.0-SNAPSHOT
    val match = Regex("""^(\d+)(?:\.(\d+))?(?:\.(\d+))?(.*)$""").matchEntire(v) ?: return@let v
    val (major, minor, patch, rest) = match.destructured
    "$major.${minor.ifEmpty { "0" }}.${patch.ifEmpty { "0" }}$rest"
}
val npmPackageDir = layout.buildDirectory.dir("npm/package")
val libraryDistribution = tasks.named("jsBrowserProductionLibraryDistribution")

val jsNpmPackageDir = tasks.register<Sync>("jsNpmPackageDir") {
    group = "build"
    description = "Assembles the npm package $npmPackageName in build/npm/package"
    dependsOn(libraryDistribution)
    from(libraryDistribution.map { it.outputs.files }) {
        include("*.mjs")
        into("kotlin")
    }
    from("npm")
    into(npmPackageDir)
    val name = npmPackageName
    val version = npmPackageVersion
    inputs.property("npmPackage", "$name@$version")
    doLast {
        val dir = npmPackageDir.get().asFile
        if (!dir.resolve("kotlin/lumeer-data-filters.mjs").isFile) throw GradleException("kotlin/lumeer-data-filters.mjs not found in $dir")
        dir.resolve("package.json").writeText(
            """
            |{
            |  "name": "$name",
            |  "version": "$version",
            |  "description": "Lumeer data filters: filterDocumentsAndLinksByQuery and filterDocumentsAndLinksDataByQuery of @lumeer/data-filters 0.8.6 (Kotlin Multiplatform build)",
            |  "keywords": ["data", "filters", "constraints"],
            |  "author": "Lumeer",
            |  "license": "GPL-3.0-or-later",
            |  "repository": {
            |    "type": "git",
            |    "url": "git+https://github.com/Lumeer/engine.git",
            |    "directory": "data-filters"
            |  },
            |  "type": "module",
            |  "sideEffects": false,
            |  "main": "./index.mjs",
            |  "module": "./index.mjs",
            |  "types": "./index.d.ts",
            |  "exports": {
            |    ".": {
            |      "types": "./index.d.ts",
            |      "default": "./index.mjs"
            |    }
            |  },
            |  "files": ["index.mjs", "index.d.ts", "kotlin/*.mjs", "README.md"],
            |  "publishConfig": {
            |    "access": "public"
            |  }
            |}
            |""".trimMargin()
        )
    }
}

tasks.register<Tar>("jsNpmPackage") {
    group = "build"
    description = "Packs the npm package $npmPackageName into build/npm/lumeer-data-filters-kmp-$npmPackageVersion.tgz"
    from(jsNpmPackageDir)
    into("package")
    compression = Compression.GZIP
    // the same content gives the same tarball (the integrity in web-ui's package-lock stays valid)
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    archiveFileName.set("lumeer-data-filters-kmp-$npmPackageVersion.tgz")
    destinationDirectory.set(layout.buildDirectory.dir("npm"))
}

// -Dparity.vectors=<file> and -Dparity.filterDataVectors=<file> replace the committed vectors
tasks.named<Test>("jvmTest") {
    System.getProperties().stringPropertyNames().filter { it.startsWith("parity.") }.forEach { systemProperty(it, System.getProperty(it)) }
}
// on JS (Node) the vectors are read from the paths in environment variables of the same names; TZ is the zone they were made in
tasks.withType<org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest>().configureEach {
    environment("TZ", "Europe/Prague")
    environment("parity.vectors", System.getProperty("parity.vectors") ?: file("src/jvmTest/resources/parity-vectors.json.gz").absolutePath)
    environment("parity.filterDataVectors", System.getProperty("parity.filterDataVectors") ?: file("src/jvmTest/resources/filter-data-vectors.json.gz").absolutePath)
}
