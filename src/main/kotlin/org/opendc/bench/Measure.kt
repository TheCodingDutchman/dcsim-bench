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

package org.opendc.bench

import mu.KotlinLogging
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.launch.RunSettings
import org.opendc.bench.launch.runPoint
import org.opendc.bench.report.OutputFiles
import org.opendc.bench.synthetic.GeneratedTraces
import org.opendc.bench.trace.TraceReading
import org.opendc.bench.trace.TraceShape
import org.opendc.bench.trace.inspectTrace
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

/** Runs every point and repeat of the grid that has no row yet, and returns how many rows it wrote. */
fun measure(job: MeasureJob): Int {
    val shapes = shapesOf(job.grid.pointWorkloads(), job.tracesRoot)
    OutputFiles.claim(job.out, job.settings.simulator)
    val done = OutputFiles.doneKeys(job.out)
    var written = 0

    val traces = job.generatedTraces()
    try {
        for (point in job.grid.points()) {
            if (job.only.isNotEmpty() && point.id !in job.only) {
                continue
            }

            for (repeat in 1..job.grid.repeats) {
                if (written >= job.maxPoints) {
                    return written
                }
                if ("${point.id}#$repeat" in done) {
                    continue
                }

                logger.info { "Running ${point.id} (repeat $repeat)" }
                val measurement =
                    runPoint(
                        point = point,
                        repeat = repeat,
                        shape = shapes.getValue(point.workload.name),
                        tracesRoot = traces.rootFor(point.workload),
                        workDir = job.work.resolve(point.id),
                        settings = job.settings,
                        log = job.out.resolve("logs").resolve("${point.id}-$repeat.log"),
                        runMain = job.runMain,
                    )

                OutputFiles.writeRow(job.out, measurement)
                OutputFiles.writeSeries(job.out, measurement)
                written += 1
                logger.info { "${point.id}: ${measurement.end.label} after ${"%.1f".format(measurement.wallSeconds)} s" }
            }
        }
    } finally {
        traces.close()
        OutputFiles.mergeRows(job.out)
    }

    return written
}

/**
 * @property work Where points run and synthetic traces are generated.
 *   On a cluster this is node-local storage, so that timings do not pay for a shared file system.
 * @property only The point ids to run; when empty, every point runs.
 * @property maxPoints How many rows to write before stopping, so that a campaign fits a job's time limit.
 */
data class MeasureJob(
    val grid: Grid,
    val tracesRoot: Path,
    val out: Path,
    val settings: RunSettings,
    val work: Path = out.resolve("work"),
    val only: Set<String> = emptySet(),
    val maxPoints: Int = Int.MAX_VALUE,
    val runMain: String = settings.simulator.runMain,
)

/** Named after this process, so that two commands sharing a work directory never remove each other's traces. */
fun MeasureJob.generatedTraces(): GeneratedTraces = GeneratedTraces(work.resolve("generated-${ProcessHandle.current().pid()}"), tracesRoot)

/** @throws IllegalArgumentException naming the first trace that cannot be read. */
fun shapesOf(
    workloads: List<PointWorkload>,
    tracesRoot: Path,
): Map<String, TraceShape> =
    when (val inventory = inventory(workloads, tracesRoot)) {
        is Inventory.Complete -> inventory.shapes
        is Inventory.Broken -> throw IllegalArgumentException(inventory.describe())
    }

/** @throws IllegalArgumentException naming the first trace that cannot be read. */
fun requireReadable(
    workloads: List<PointWorkload>,
    tracesRoot: Path,
) {
    shapesOf(workloads, tracesRoot)
}

sealed interface Inventory {
    data class Complete(val shapes: Map<String, TraceShape>) : Inventory

    data class Broken(val trace: String, val reading: TraceReading) : Inventory {
        fun describe(): String =
            when (reading) {
                is TraceReading.Readable -> "trace '$trace' is readable"
                is TraceReading.Missing -> "trace '$trace' has no ${reading.table} table"
                is TraceReading.Unreadable -> "trace '$trace': the ${reading.table} table could not be read: ${reading.message}"
            }
    }
}

fun inventory(
    workloads: List<PointWorkload>,
    tracesRoot: Path,
): Inventory {
    val shapes = mutableMapOf<String, TraceShape>()
    for (workload in workloads) {
        val synthetic = workload.synthetic
        if (synthetic != null) {
            shapes[workload.name] = synthetic.shape
            continue
        }

        when (val reading = inspectTrace(tracesRoot.resolve(workload.path))) {
            is TraceReading.Readable -> shapes[workload.name] = reading.shape
            is TraceReading.Missing, is TraceReading.Unreadable -> return Inventory.Broken(workload.name, reading)
        }
    }
    return Inventory.Complete(shapes)
}
