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
import org.opendc.bench.run.RUN_MAIN
import org.opendc.bench.synthetic.GeneratedTraces
import org.opendc.bench.trace.TraceReading
import org.opendc.bench.trace.TraceShape
import org.opendc.bench.trace.inspectTrace
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

/** Every trace of a grid read, or the first one that could not be. */
sealed interface Inventory {
    data class Complete(val shapes: Map<String, TraceShape>) : Inventory

    data class Broken(val trace: String, val reading: TraceReading) : Inventory
}

/** The shape of each trace: a stored one from its footers, a synthetic one from its properties, without generating it. */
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

fun describe(broken: Inventory.Broken): String =
    when (val reading = broken.reading) {
        is TraceReading.Readable -> "trace '${broken.trace}' is readable"
        is TraceReading.Missing -> "trace '${broken.trace}' has no ${reading.table} table"
        is TraceReading.Unreadable -> "trace '${broken.trace}': the ${reading.table} table could not be read: ${reading.message}"
    }

/**
 * Which points to run, from where, into which directory, with which entrypoint.
 *
 * @property work Where a point runs while it is measured, and where its synthetic trace is generated:
 *   node-local storage on a cluster, so that its timings do not pay for a shared file system.
 * @property only When not empty, the point ids to run and nothing else.
 * @property maxPoints How many rows to write before stopping, so a run fits a job's time limit.
 */
data class MeasureJob(
    val grid: Grid,
    val tracesRoot: Path,
    val out: Path,
    val settings: RunSettings,
    val work: Path = out.resolve("work"),
    val only: Set<String> = emptySet(),
    val maxPoints: Int = Int.MAX_VALUE,
    val runMain: String = RUN_MAIN,
)

/**
 * Runs every point and repeat of the grid that has no row yet, and writes the row and the series of
 * each run as soon as it ends. A synthetic trace is generated before the first of its points runs,
 * and removed when the next trace is due. Rebuilds the merged CSV however the campaign ends, and
 * returns how many rows it wrote.
 */
fun measure(job: MeasureJob): Int {
    val shapes =
        when (val inventory = inventory(job.grid.pointWorkloads(), job.tracesRoot)) {
            is Inventory.Complete -> inventory.shapes
            is Inventory.Broken -> throw IllegalArgumentException(describe(inventory))
        }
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

/** Under a name of this process, so that two commands that share a work directory never remove each other's traces. */
fun MeasureJob.generatedTraces(): GeneratedTraces = GeneratedTraces(work.resolve("generated-${ProcessHandle.current().pid()}"), tracesRoot)
