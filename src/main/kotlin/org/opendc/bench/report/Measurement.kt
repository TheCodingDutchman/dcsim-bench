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
import org.opendc.bench.run.Simulator
import org.opendc.bench.trace.TraceShape

data class Measurement(
    val point: GridPoint,
    val repeat: Int,
    val simulator: Simulator,
    val shape: TraceShape,
    val activeProcessors: Int,
    val predicted: Prediction,
    val exitCode: Int,
    val end: RunEnd,
    val wallSeconds: Double,
    val memory: ProcessMemory,
    val peak: PeakMemory,
    val recording: RecordingReading,
    val outputBytes: Long,
) {
    val key: String get() = "${point.id}#$repeat"

    val stem: String get() = "${point.id}-$repeat"
}

/** A clean exit is [Finished] only if `simulate()` returned. Otherwise it is [ExitReason.UNKNOWN]. */
sealed interface RunEnd {
    data class Finished(val simulateSeconds: Double) : RunEnd

    data object TimedOut : RunEnd

    data class Exited(val reason: ExitReason) : RunEnd

    val label: String
        get() =
            when (this) {
                is Finished -> "OK"
                TimedOut -> "TIMEOUT"
                is Exited -> reason.name
            }
}

sealed interface ProcessMemory {
    data class Sampled(val summary: ProcSummary) : ProcessMemory

    data object Unsampled : ProcessMemory
}
