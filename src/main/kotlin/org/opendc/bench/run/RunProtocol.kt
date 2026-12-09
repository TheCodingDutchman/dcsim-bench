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

package org.opendc.bench.run

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import mu.KotlinLogging
import java.io.IOException
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines

// The run on OpenDC 2 loads this file on a class path without the SDK, so nothing in this file may name a type of the SDK.

private val logger = KotlinLogging.logger {}

private const val KB_PER_MB = 1024.0
private const val BYTES_PER_MB = 1024.0 * 1024.0

private val WHITESPACE = Regex("\\s+")

/**
 * The OpenDC release that simulates a point, with the entry point of its run.
 * The two releases share the names of their classes, so each run has a class path with one of them only.
 */
enum class Simulator(
    val title: String,
    val runMain: String,
) {
    OPENDC3("OpenDC 3", "org.opendc.bench.run.RunScenarioKt"),
    OPENDC2("OpenDC 2", "org.opendc.bench.run.RunOpendc2ScenarioKt"),
}

const val REQUEST_FILE = "run.json"
const val OUTPUT_DIR = "output"
const val SIMULATED_FILE = "simulated.json"
const val PEAK_MEMORY_FILE = "peak-memory.json"

const val EXIT_OK = 0

// The codes a run chooses start at twenty to stay clear of those it does not choose: 1 for an
// uncaught error, 3 under -XX:+ExitOnOutOfMemoryError, and 128 plus the signal when it is killed.
const val EXIT_INVALID_SPEC = 20
const val EXIT_SIMULATION_ERROR = 21

const val EXIT_ON_OUT_OF_MEMORY = "-XX:+ExitOnOutOfMemoryError"
const val JVM_OUT_OF_MEMORY = 3

/** The wall-clock seconds the simulation took. */
@Serializable
data class Simulated(val seconds: Double)

@Serializable
sealed interface PeakMemory {
    @Serializable
    @SerialName("measured")
    data class Measured(
        val residentMb: Double,
        val liveHeapMb: Double,
    ) : PeakMemory

    /** Off Linux, or when the run wrote no report because it ran out of memory or was killed. */
    @Serializable
    @SerialName("unmeasured")
    data object Unmeasured : PeakMemory
}

fun peakMemoryOf(text: String): PeakMemory =
    try {
        Json.decodeFromString(PeakMemory.serializer(), text)
    } catch (e: IllegalArgumentException) {
        PeakMemory.Unmeasured
    }

/** Writes the peak memory of this JVM, which a run does last. */
fun writePeakMemory(file: Path) {
    try {
        Files.writeString(file, Json.encodeToString(PeakMemory.serializer(), peakMemory()))
    } catch (e: IOException) {
        logger.warn { "Could not write the peak memory report: ${e.message}" }
    }
}

private fun peakMemory(): PeakMemory {
    val status = Path.of("/proc/self/status")
    if (!status.exists()) {
        return PeakMemory.Unmeasured
    }

    val residentKb =
        status.readLines().firstOrNull { it.startsWith("VmHWM:") }?.split(WHITESPACE)?.getOrNull(1)?.toDoubleOrNull()
            ?: return PeakMemory.Unmeasured
    val liveHeap =
        ManagementFactory
            .getMemoryPoolMXBeans()
            .filter { it.type == MemoryType.HEAP }
            .sumOf { it.peakUsage?.used ?: 0L }

    return PeakMemory.Measured(residentMb = residentKb / KB_PER_MB, liveHeapMb = liveHeap / BYTES_PER_MB)
}

enum class ExitReason { OK, INVALID_SPEC, SIMULATION_ERROR, OOM, UNKNOWN }

fun exitReasonOf(code: Int): ExitReason =
    when (code) {
        EXIT_OK -> ExitReason.OK
        EXIT_INVALID_SPEC -> ExitReason.INVALID_SPEC
        EXIT_SIMULATION_ERROR -> ExitReason.SIMULATION_ERROR
        JVM_OUT_OF_MEMORY -> ExitReason.OOM
        else -> ExitReason.UNKNOWN
    }
