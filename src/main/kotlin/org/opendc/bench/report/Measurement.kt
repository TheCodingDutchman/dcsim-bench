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

package org.opendc.bench.report

import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.Prediction
import org.opendc.bench.probe.ProcSummary
import org.opendc.bench.probe.RecordingReading
import org.opendc.bench.run.ExitReason
import org.opendc.bench.run.PeakMemory
import org.opendc.bench.trace.TraceShape

/** Whether the run's `/proc` could be read while it ran, which it can on Linux only. */
sealed interface ProcessMemory {
    data class Sampled(val summary: ProcSummary) : ProcessMemory

    data object Unsampled : ProcessMemory
}

/** How a run ended, as the profiler tells it. */
sealed interface RunEnd {
    /** Exited cleanly once `simulate()` had returned, which took [simulateSeconds]. */
    data class Finished(val simulateSeconds: Double) : RunEnd

    /** Killed by the profiler at the point's timeout. */
    data object TimedOut : RunEnd

    /** Exited by itself for [reason]; a clean exit that left no simulated seconds is [ExitReason.UNKNOWN]. */
    data class Exited(val reason: ExitReason) : RunEnd

    /** The `exit_reason` cell. */
    val label: String
        get() =
            when (this) {
                is Finished -> "OK"
                TimedOut -> "TIMEOUT"
                is Exited -> reason.name
            }
}

/**
 * Everything one run of one point yielded, as measured from outside its JVM.
 *
 * @property heapMb The `-Xmx` the run's JVM ran under.
 * @property predicted What the shipped model predicts for this point.
 * @property peak What the run itself reported as it exited.
 * @property stem The file stem of this run's per-point files.
 */
data class Measurement(
    val point: GridPoint,
    val repeat: Int,
    val shape: TraceShape,
    val activeProcessors: Int,
    val heapMb: Int,
    val predicted: Prediction,
    val exitCode: Int,
    val end: RunEnd,
    val wallSeconds: Double,
    val memory: ProcessMemory,
    val peak: PeakMemory,
    val recording: RecordingReading,
    val outputBytes: Long,
    val stem: String = "${point.id}-$repeat",
) {
    /** What a restart checks against to skip this run. */
    val key: String get() = "${point.id}#$repeat"
}
