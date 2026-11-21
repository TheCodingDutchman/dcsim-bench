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
): ArrayList<Measurement> {
    val measurements = ArrayList<Measurement>()
    val predicted = shippedPrediction(point, shape)
    var lowHeap = 0
    var highHeap = 2 * predicted.peakMemoryMb.toInt()
    var currentHeap = predicted.peakMemoryMb.toInt()

    fun probeAt(heapMb: Int): Measurement {
        logger.info { "${point.id}: trying with $heapMb MB (predicted ${predicted.peakMemoryMb.toInt()})" }
        return runPoint(
            point = point,
            repeat = repeat,
            shape = shape,
            tracesRoot = tracesRoot,
            workDir = workDir,
            settings = settings,
            log = logsDir.resolve("${point.id}-${heapMb}MB-$repeat.log"),
            env = env,
            heapOverrideMb = heapMb,
        )
    }


    var failed = false
    var iter = 0
    do {
        logger.debug { "Running ${point.id} with $currentHeap MB" }
        val measurement = probeAt(currentHeap)
        measurements.add(measurement)

        val timedOut = measurement.end == RunEnd.TimedOut
        if (timedOut) {
            if (iter == 0) {
                logger.warn { "${point.id} timed out with the predicted memory. Increasing to 2x the prediction, but this may be caused by a too low configured timeout."}
                lowHeap = currentHeap
                currentHeap = highHeap

                iter++

                continue
            } else if (iter == 1 && currentHeap == highHeap) {
                logger.error { "${point.id} times out with 2x the predicted memory. There might be an issue with the point configuration, or the timeout is too low." }
                failed = true
                break
            }
        }

        // Out of Memory or timed out
        if (measurement.exitCode == 3 || timedOut) {
            if (timedOut)
                logger.warn { "${point.id} with $currentHeap MB timed out, acting as if OOM" }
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

            logger.debug { "Running ${point.id} with $currentHeap MB" }

            val measurement = probeAt(currentHeap)
            measurements.add(measurement)

            if (measurement.end == RunEnd.TimedOut) {
                break
            }
        } while (currentHeap <= limit)
    }

    return measurements
}

fun searchIdealMemory(job: MeasureJob, increaseAfterFound: Boolean): Int {
    val shapes =
        when (val inventory = inventory(job.grid.traces, job.tracesRoot)) {
            is Inventory.Complete -> inventory.shapes
            is Inventory.Broken -> throw IllegalArgumentException(describe(inventory))
        }
    val done = OutputFiles.doneKeys(job.out)
    var written = 0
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
                val measurements =
                    runReqMemProbePoint(
                        point = point,
                        repeat = repeat,
                        shape = shapes.getValue(point.trace.name),
                        tracesRoot = job.tracesRoot.resolve(point.trace.path),
                        workDir = job.work.resolve(point.id),
                        settings = job.settings,
                        logsDir = job.out.resolve("logs"),
                        increaseAfterFound = increaseAfterFound
                    )

                for (measurement in measurements) {
                    OutputFiles.writeRow(job.out, measurement)
                    OutputFiles.writeSeries(job.out, measurement)
                    written += 1
                    logger.info { "${point.id}: ${measurement.end.label} after ${"%.1f".format(measurement.wallSeconds)} s" }
                }
            }
        }
    } finally {
        OutputFiles.mergeRows(job.out)
    }
    return written
}
