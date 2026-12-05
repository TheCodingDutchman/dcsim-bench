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

package org.opendc.bench.experiments

import mu.KotlinLogging
import org.opendc.bench.Inventory
import org.opendc.bench.MeasureJob
import org.opendc.bench.describe
import org.opendc.bench.generatedTraces
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.shippedPrediction
import org.opendc.bench.inventory
import org.opendc.bench.launch.RunSettings
import org.opendc.bench.launch.runPoint
import org.opendc.bench.report.Measurement
import org.opendc.bench.report.OutputFiles
import org.opendc.bench.report.RunEnd
import org.opendc.bench.run.ExitReason
import org.opendc.bench.run.RUN_MAIN
import org.opendc.bench.trace.TraceShape
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

/** The coarsest tolerance of a search. `RESOLUTION_MB` in `dcsim_bench_plots/search.py` must match it. */
const val MAX_TOLERANCE_MB = 64

private const val RISE_LIMIT = 1.5
private const val RISE_STEPS = 20

/** Searches the smallest heap of every point from its shipped prediction, and returns how many rows it wrote. */
fun searchIdealMemory(
    job: MeasureJob,
    increaseAfterFound: Boolean,
    toleranceMb: Int = MAX_TOLERANCE_MB,
): Int {
    val shapes =
        when (val inventory = inventory(job.grid.pointWorkloads(), job.tracesRoot)) {
            is Inventory.Complete -> inventory.shapes
            is Inventory.Broken -> throw IllegalArgumentException(describe(inventory))
        }
    val done = OutputFiles.doneKeys(job.out)
    var written = 0

    val starts =
        job.grid.points()
            .filter { job.only.isEmpty() || it.id in job.only }
            .map { it.copy(maxHeapMb = shippedPrediction(it, shapes.getValue(it.workload.name)).peakMemoryMb.toInt()) }
            .distinct()

    val traces = job.generatedTraces()
    try {
        for (point in starts) {
            for (repeat in 1..job.grid.repeats) {
                if (written >= job.maxPoints) {
                    return written
                }
                if ("${point.id}#$repeat" in done) {
                    continue
                }

                logger.info { "Running ${point.id} (repeat $repeat)" }
                val measurements =
                    runReqMemProbePoint(
                        point = point,
                        repeat = repeat,
                        shape = shapes.getValue(point.workload.name),
                        tracesRoot = traces.rootFor(point.workload),
                        workDir = job.work.resolve(point.id),
                        settings = job.settings,
                        logsDir = job.out.resolve("logs"),
                        increaseAfterFound = increaseAfterFound,
                        toleranceMb = toleranceMb,
                        runMain = job.runMain,
                        opendc2 = job.opendc2,
                    )

                for (measurement in measurements) {
                    OutputFiles.writeRow(job.out, measurement)
                    OutputFiles.writeSeries(job.out, measurement, job.opendc2)
                    written += 1
                    logger.info { "${measurement.point.id}: ${measurement.end.label} after ${"%.1f".format(measurement.wallSeconds)} s" }
                }
            }
        }
    } finally {
        traces.close()
        OutputFiles.mergeRows(job.out)
    }

    return written
}

/**
 * Bisects the smallest heap under which [point] finishes, starting at its [GridPoint.maxHeapMb] and never above twice it.
 * `dcsim_bench_plots/search.py` replays this bisection from the runs, so keep the two in step.
 */
fun runReqMemProbePoint(
    point: GridPoint,
    repeat: Int,
    shape: TraceShape,
    tracesRoot: Path,
    workDir: Path,
    settings: RunSettings,
    logsDir: Path,
    increaseAfterFound: Boolean,
    toleranceMb: Int = MAX_TOLERANCE_MB,
    runMain: String = RUN_MAIN,
    env: Map<String, String> = emptyMap(),
    opendc2: Boolean = false,
): List<Measurement> {
    val measurements = mutableListOf<Measurement>()
    var lowHeap = 0
    var highHeap = 2 * point.maxHeapMb
    var currentHeap = point.maxHeapMb

    fun probeAt(heapMb: Int): Measurement {
        val probe = point.copy(maxHeapMb = heapMb)
        logger.info { "${point.id}: trying with $heapMb MB" }

        return runPoint(
            point = probe,
            repeat = repeat,
            shape = shape,
            tracesRoot = tracesRoot,
            workDir = workDir,
            settings = settings,
            log = logsDir.resolve("${probe.id}-$repeat.log"),
            runMain = runMain,
            env = env,
            opendc2 = opendc2
        )
    }

    var failed = false
    var iter = 0
    do {
        val measurement = probeAt(currentHeap)
        measurements.add(measurement)

        val timedOut = measurement.end == RunEnd.TimedOut
        if (timedOut) {
            if (iter == 0) {
                logger.warn {
                    "${point.id} timed out with the predicted memory. Increasing to 2x the prediction, " +
                        "but this may be caused by a too low configured timeout."
                }
                lowHeap = currentHeap
                currentHeap = highHeap

                iter++

                continue
            } else if (iter == 1 && currentHeap == highHeap) {
                logger.error {
                    "${point.id} times out with 2x the predicted memory. " +
                        "There might be an issue with the point configuration, or the timeout is too low."
                }
                failed = true
                break
            }
        }

        if (measurement.end == RunEnd.Exited(ExitReason.OOM) || timedOut) {
            if (timedOut) {
                logger.warn { "${point.id} with $currentHeap MB timed out, acting as if OOM" }
            }
            lowHeap = currentHeap
        } else {
            highHeap = currentHeap
        }

        currentHeap = (highHeap + lowHeap) / 2
        iter++
    } while (highHeap - lowHeap >= toleranceMb)

    logger.info { "${point.id} minimum required memory: $currentHeap MB" }

    if (!failed && increaseAfterFound) {
        logger.info { "Increasing memory for ${point.id} up to ${(currentHeap * RISE_LIMIT).toInt()} MB" }

        for (heap in heapsAfterSearch(currentHeap)) {
            val measurement = probeAt(heap)
            measurements.add(measurement)

            if (measurement.end == RunEnd.TimedOut) {
                break
            }
        }
    }

    return measurements
}

/**
 * The heaps tried after a search has found [minimumMb]: from one step above it to the first step past 1.5 times it.
 * A step is a twentieth of the minimum, and at least 1 MiB.
 */
fun heapsAfterSearch(minimumMb: Int): List<Int> {
    val limit = (minimumMb * RISE_LIMIT).toInt()
    val increment = maxOf(1, minimumMb / RISE_STEPS)

    return buildList {
        var heap = minimumMb
        do {
            heap += increment
            add(heap)
        } while (heap <= limit)
    }
}
