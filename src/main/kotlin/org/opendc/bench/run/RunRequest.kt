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
import org.opendc.sdk.model.experiment.ScenarioSpec
import org.opendc.sdk.model.serialization.SdkJson

/** The measured JVM's entrypoint, started with the absolute path of a [RunRequest] file. */
const val RUN_MAIN = "org.opendc.bench.run.RunScenarioKt"

/** The request's name in a workspace; everything the run leaves lands beside it under the names below. */
const val REQUEST_FILE = "run.json"

/** The scenario's parquet, under `raw-output/0/seed=0/`. */
const val OUTPUT_DIR = "output"

/** Holds [Simulated], written once `simulate()` returns. */
const val SIMULATED_FILE = "simulated.json"

/** Holds [PeakMemory], written on every exit short of an out-of-memory or a kill. */
const val PEAK_MEMORY_FILE = "peak-memory.json"

// The codes a run chooses start at twenty to stay clear of those it does not choose: 1 for an
// uncaught error, 3 under -XX:+ExitOnOutOfMemoryError, and 128 plus the signal when it is killed.

const val EXIT_OK = 0

/** The request could not be read, or its scenario does not validate. */
const val EXIT_INVALID_SPEC = 20

const val EXIT_SIMULATION_ERROR = 21

/** Every run's JVM is started with this, so running out of heap ends it with [JVM_OUT_OF_MEMORY]. */
const val EXIT_ON_OUT_OF_MEMORY = "-XX:+ExitOnOutOfMemoryError"

const val JVM_OUT_OF_MEMORY = 3

/**
 * One scenario for the measured JVM to simulate.
 *
 * @property inputs The absolute traces root the scenario's references resolve under.
 */
@Serializable
data class RunRequest(
    val scenario: ScenarioSpec,
    val inputs: String,
)

/** The wall-clock seconds `simulate()` took. */
@Serializable
data class Simulated(val seconds: Double)

/** The highest the run's memory reached, as far as the run itself can tell. */
@Serializable
sealed interface PeakMemory {
    /**
     * @property residentMb The most of the machine's memory the process held at once.
     * @property liveHeapMb The most heap its objects occupied at once.
     */
    @Serializable
    @SerialName("measured")
    data class Measured(
        val residentMb: Double,
        val liveHeapMb: Double,
    ) : PeakMemory

    /** Nothing could be read, such as off Linux or for a run that was killed. */
    @Serializable
    @SerialName("unmeasured")
    data object Unmeasured : PeakMemory
}

/** Reads what a run wrote to [PEAK_MEMORY_FILE]. Anything that does not decode is [PeakMemory.Unmeasured]. */
fun peakMemoryOf(text: String): PeakMemory =
    try {
        SdkJson.json.decodeFromString(PeakMemory.serializer(), text)
    } catch (e: IllegalArgumentException) {
        PeakMemory.Unmeasured
    }

/** Why a run that exited by itself ended. */
enum class ExitReason { OK, INVALID_SPEC, SIMULATION_ERROR, OOM, UNKNOWN }

fun exitReasonOf(code: Int): ExitReason =
    when (code) {
        EXIT_OK -> ExitReason.OK
        EXIT_INVALID_SPEC -> ExitReason.INVALID_SPEC
        EXIT_SIMULATION_ERROR -> ExitReason.SIMULATION_ERROR
        JVM_OUT_OF_MEMORY -> ExitReason.OOM
        else -> ExitReason.UNKNOWN
    }
