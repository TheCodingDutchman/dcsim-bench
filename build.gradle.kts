/*
 * Copyright (c) 2026 AtLarge Research
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.spotless)
    application
}

description = "Measures what OpenDC simulations cost over a grid of traces and settings"

val opendcVersion: String by project
val opendc2Version: String by project

repositories {
    // OpenDC resolves from maven local only, and nothing else does
    exclusiveContent {
        forRepository { mavenLocal() }
        filter { includeGroupByRegex("org\\.opendc(\\..+)?") }
    }
    mavenCentral()
}

kotlin {
    jvmToolchain(libs.versions.java.get().toInt())
}

// OpenDC 2 and OpenDC 3 share the names of their classes, so a run on OpenDC 2 cannot have the SDK on its class path.
// It runs on the classes of this project and on these libraries.
val opendc2: Configuration by configurations.creating {
    isCanBeConsumed = false
    attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
}

dependencies {
    implementation("org.opendc.sdk:opendc-sdk-model:$opendcVersion")
    implementation("org.opendc.sdk:opendc-sdk-runner:$opendcVersion")
    implementation(libs.clikt5)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlin.logging)

    runtimeOnly(libs.log4j.core)
    runtimeOnly(libs.log4j.slf4j)

    // RunOpendc2Scenario.kt calls the experiment runner of OpenDC 2, which is there only when that run starts.
    // This module shares no package with OpenDC 3. Its dependencies do, so they stay off the compile class path.
    compileOnly("org.opendc.experiments:opendc-experiments-base:$opendc2Version") { isTransitive = false }

    opendc2("org.opendc.experiments:opendc-experiments-base:$opendc2Version")
    opendc2(kotlin("stdlib"))
    opendc2(libs.kotlinx.serialization.json)
    opendc2(libs.kotlin.logging)
    opendc2(libs.log4j.core)
    opendc2(libs.log4j.slf4j)

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

application {
    applicationName = "dcsim-bench"
    mainClass.set("org.opendc.bench.MainKt")
}

tasks.named<CreateStartScripts>("startScripts") {
    doLast {
        val script = windowsScript
        script.writeText(
            script.readText().replace(
                Regex("""(?m)^set CLASSPATH=.*$"""),
                """set CLASSPATH=%APP_HOME%\\lib\\*""",
            ),
        )
    }
}

/** Passes the class path of an OpenDC 2 run to a profiler that Gradle starts. The installed tool takes it from `lib-opendc2`. */
class Opendc2Classpath(
    @get:Classpath val classpath: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = listOf("-Dorg.opendc.bench.opendc2.classpath=${classpath.asPath}")
}

// The classes of this project go first, so that its log4j2.xml is the one in use and not one that OpenDC 2 ships.
val opendc2Classpath = Opendc2Classpath(sourceSets.main.get().output + opendc2)

tasks.named<JavaExec>("run") {
    jvmArgumentProviders.add(opendc2Classpath)
}

tasks.test {
    useJUnitPlatform()
    val log4jConfig = layout.projectDirectory.file("gradle/log4j2-test.xml").asFile
    inputs.file(log4jConfig).withPropertyName("log4jConfig").withPathSensitivity(PathSensitivity.NONE)
    // Passed through an argument provider so the absolute path stays out of the build cache key
    jvmArgumentProviders.add(CommandLineArgumentProvider { listOf("-Dlog4j2.configurationFile=${log4jConfig.absolutePath}") })
    jvmArgumentProviders.add(opendc2Classpath)
}

spotless {
    kotlin {
        ktlint()
        trimTrailingWhitespace()
        endWithNewline()
        licenseHeaderFile(layout.projectDirectory.file("gradle/license-header.txt"))
    }
    kotlinGradle {
        ktlint()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

val publicGrid = layout.projectDirectory.file("src/main/resources/grids/public.json")
val measurements = layout.buildDirectory.dir("profiler")

distributions {
    main {
        contents {
            from("das5") { into("das5") }
            from("src/main/resources/grids") { into("grids") }
            from(opendc2) { into("lib-opendc2") }
        }
    }
}

tasks.register<JavaExec>("profile") {
    group = "profiling"
    description = "Measure the public grid on this machine, into build/profiler"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set(application.mainClass)
    jvmArgumentProviders.add(opendc2Classpath)
    args(
        "measure",
        "--grid",
        publicGrid.asFile.path,
        "--traces",
        layout.projectDirectory.asFile.path,
        "--out",
        measurements.get().asFile.path,
    )
}

val uvSync =
    tasks.register<Exec>("uvSync") {
        group = "profiling"
        description = "Install the plotting package's locked Python environment with uv"
        commandLine("uv", "sync", "--frozen")
    }

tasks.register<Exec>("plots") {
    group = "profiling"
    description = "Render the figures from build/profiler into build/profiler/figures"
    dependsOn(uvSync)
    commandLine(
        "uv",
        "run",
        "dcsim-bench-plots",
        measurements.get().asFile.path,
        measurements.get().dir("figures").asFile.path,
    )
}

tasks.register<Exec>("pythonTest") {
    group = "verification"
    description = "Run the plotting package's pytest suite"
    dependsOn(uvSync)
    commandLine("uv", "run", "pytest")
}

val wheel = layout.buildDirectory.dir("python/wheel")
val requirements = layout.buildDirectory.file("python/requirements.txt")

val uvBuild =
    tasks.register<Exec>("uvBuild") {
        group = "profiling"
        description = "Build the plotting package's wheel into build/python/wheel"
        dependsOn(uvSync)
        inputs.files("pyproject.toml", "uv.lock")
        inputs.dir("src/main/python")
        outputs.dir(wheel)
        commandLine("uv", "build", "--wheel", "--out-dir", wheel.get().asFile.path)
    }

val uvExport =
    tasks.register<Exec>("uvExport") {
        group = "profiling"
        description = "Write the plotting package's pinned dependencies to build/python/requirements.txt"
        inputs.files("pyproject.toml", "uv.lock")
        outputs.file(requirements)
        commandLine(
            "uv", "export", "--format", "requirements-txt", "--no-dev", "--no-emit-project", "--no-hashes",
            "--output-file", requirements.get().asFile.path,
        )
    }

tasks.register<Tar>("das5Bundle") {
    group = "profiling"
    description = "Bundle the distribution and the plotting wheel for upload to DAS-5"
    archiveFileName.set("dcsim-bench-das5.tar")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    from(tasks.installDist) { into("dcsim-bench") }
    from(uvBuild) { into("dcsim-bench/python") }
    from(uvExport) { into("dcsim-bench/python") }
}
