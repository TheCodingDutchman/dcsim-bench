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
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.shippedPrediction
import org.opendc.bench.inventory
import org.opendc.bench.launch.RunSettings
import org.opendc.bench.launch.runPoint
import org.opendc.bench.report.Measurement
import org.opendc.bench.report.OutputFiles
import org.opendc.bench.report.RunEnd
import org.opendc.bench.run.ExitReason
import org.opendc.bench.trace.TraceShape
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

fun runReqMemProbePoint(
    point: GridPoint,
    repeat: Int,
    shape: TraceShape,
    tracesRoot: Path,
    workDir: Path,
    settings: RunSettings,
    logsDir: Path,
    increaseAfterFound: Boolean,
    env: Map<String, String> = emptyMap(),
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
            env = env,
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
    } while (highHeap - lowHeap >= 64)

    logger.info { "${point.id} minimum required memory: $currentHeap MB" }

    if (!failed && increaseAfterFound) {
        val limit = (currentHeap * 1.5).toInt()
        logger.info { "Increasing memory for ${point.id} up to $limit MB" }

        val increment = currentHeap / 20
        do {
            currentHeap += increment

            val measurement = probeAt(currentHeap)
            measurements.add(measurement)

            if (measurement.end == RunEnd.TimedOut) {
                break
            }
        } while (currentHeap <= limit)
    }

    return measurements
}

fun searchIdealMemory(
    job: MeasureJob,
    increaseAfterFound: Boolean,
): Int {
    val shapes =
        when (val inventory = inventory(job.grid.workloads, job.tracesRoot)) {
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
                        tracesRoot = job.tracesRoot,
                        workDir = job.work.resolve(point.id),
                        settings = job.settings,
                        logsDir = job.out.resolve("logs"),
                        increaseAfterFound = increaseAfterFound,
                    )

                for (measurement in measurements) {
                    OutputFiles.writeRow(job.out, measurement)
                    OutputFiles.writeSeries(job.out, measurement)
                    written += 1
                    logger.info { "${measurement.point.id}: ${measurement.end.label} after ${"%.1f".format(measurement.wallSeconds)} s" }
                }
            }
        }
    } finally {
        OutputFiles.mergeRows(job.out)
    }

    return written
}
