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

package org.opendc.bench.grid

import org.opendc.bench.trace.TraceShape
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.telemetry.OutputFileSpec

private const val BASE_MEMORY_MB = 80.0
private const val MEMORY_PER_HOST_MB = 0.03
private const val MEMORY_PER_MILLION_FRAGMENTS_MB = 80.0
private const val MEMORY_PER_MILLION_TASKS_MB = 2500.0

private const val BASE_SECONDS = 2.0
private const val LOAD_SECONDS_PER_MILLION_FRAGMENTS = 1.2
private const val SIMULATE_SECONDS_PER_MILLION_FRAGMENTS = 1.6
private const val SECONDS_PER_MILLION_TASKS = 1800.0

private const val EXPORT_COST_PER_HOST = 0.005
private const val FAILURE_OVERHEAD = 0.25
private const val CHECKPOINT_OVERHEAD = 0.15

/** The export interval the per-host export term was set against, the SDK's default when the model shipped. */
private const val DEFAULT_EXPORT_INTERVAL_MS = 300_000L

private const val MILLION = 1_000_000.0
private const val MS_PER_MINUTE = 60_000L

/** What a run is expected to cost: the most heap it holds, and its seconds on a core of its own. */
data class Prediction(
    val peakMemoryMb: Double,
    val cpuSeconds: Double,
)

/** The prediction of the estimator OpenDC's web service shipped, frozen as a baseline. */
fun shippedPrediction(
    point: GridPoint,
    shape: TraceShape,
): Prediction {
    val hosts = point.hosts
    val fragments = shape.fragments / MILLION
    val tasks = shape.tasks / MILLION
    val sampled = point.sampleFraction.coerceIn(0.0, 1.0)

    val memory =
        BASE_MEMORY_MB +
            MEMORY_PER_HOST_MB * hosts +
            MEMORY_PER_MILLION_FRAGMENTS_MB * fragments +
            MEMORY_PER_MILLION_TASKS_MB * tasks

    val seconds =
        BASE_SECONDS +
            LOAD_SECONDS_PER_MILLION_FRAGMENTS * fragments +
            SIMULATE_SECONDS_PER_MILLION_FRAGMENTS * fragments * sampled +
            SECONDS_PER_MILLION_TASKS * tasks * sampled

    return Prediction(peakMemoryMb = memory, cpuSeconds = seconds * exportMultiplier(point) * modelMultiplier(point))
}

/** How much writing the host table slows the run. Halving the export interval doubles the term. */
private fun exportMultiplier(point: GridPoint): Double {
    if (OutputFileSpec.HOST !in point.tables.files) {
        return 1.0
    }

    val intervalMs = (point.exportIntervalMinutes * MS_PER_MINUTE).coerceAtLeast(1L)
    return 1.0 + EXPORT_COST_PER_HOST * point.hosts * (DEFAULT_EXPORT_INTERVAL_MS.toDouble() / intervalMs)
}

/** What injecting failures and checkpointing add, each as a fraction of the run. */
private fun modelMultiplier(point: GridPoint): Double {
    val failures = if (point.failureModel.spec == NoFailureSpec) 0.0 else FAILURE_OVERHEAD
    val checkpoints = if (point.checkpointModel.spec == null) 0.0 else CHECKPOINT_OVERHEAD
    return 1.0 + failures + checkpoints
}
