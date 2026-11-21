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

package org.opendc.bench.launch

import org.opendc.bench.grid.Collector
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.heapMb
import org.opendc.bench.grid.scenario
import org.opendc.bench.grid.shippedPrediction
import org.opendc.bench.probe.ProcSampler
import org.opendc.bench.probe.readRecording
import org.opendc.bench.probe.recordingFlags
import org.opendc.bench.report.Measurement
import org.opendc.bench.report.ProcessMemory
import org.opendc.bench.report.RunEnd
import org.opendc.bench.run.EXIT_ON_OUT_OF_MEMORY
import org.opendc.bench.run.ExitReason
import org.opendc.bench.run.PeakMemory
import org.opendc.bench.run.RUN_MAIN
import org.opendc.bench.run.Simulated
import org.opendc.bench.run.exitReasonOf
import org.opendc.bench.run.peakMemoryOf
import org.opendc.bench.trace.TraceShape
import org.opendc.sdk.model.serialization.SdkJson
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.io.path.walk

/** Whether a run's recording outlives its workspace. */
sealed interface Recordings {
    data object Discard : Recordings

    /** The dump is copied to `<dir>/<stem>.jfr` when the JVM wrote one. */
    data class Keep(val dir: Path) : Recordings
}

/**
 * @property timeout How long the run may take before it is killed and the point recorded as [RunEnd.TimedOut].
 * @property histogram Whether the recording counts objects after each collection, which costs a heap walk per collection.
 * @property recordings Whether each run's recording is kept, for reading by hand what the summary does not carry.
 */
data class RunSettings(
    val timeout: Duration,
    val histogram: Boolean,
    val recordings: Recordings = Recordings.Discard,
)

/**
 * Runs [point] once in a fresh JVM of its own, which sees the whole node, and measures that JVM from
 * outside: its exit, its wall time, `/proc` while it runs, its recording and the files it leaves.
 *
 * The run's output streams into the workspace, so that a chatty run does not write to the output
 * directory while it is timed. Afterwards [log] gets the last [LOG_TAIL_LINES] lines of a finished
 * run, and every line of a run that failed or was killed.
 *
 * The workspace is removed whatever happens, and a run that is still alive is killed.
 */
fun runPoint(
    point: GridPoint,
    repeat: Int,
    shape: TraceShape,
    tracesRoot: Path,
    workDir: Path,
    settings: RunSettings,
    log: Path,
    runMain: String = RUN_MAIN,
    env: Map<String, String> = emptyMap(),
    heapOverrideMb: Int? = null,
): Measurement {
    val workspace = prepareWorkspace(point.scenario(), tracesRoot, workDir)

    try {
        val predicted = shippedPrediction(point, shape)
        val heap = heapOverrideMb ?: heapMb(point.heap, predicted.peakMemoryMb)
        val stem = if (heapOverrideMb != null) "${point.id}-${heap}MB-$repeat" else "${point.id}-$repeat"
        val command =
            runCommand(
                heapMb = heap,
                collector = point.collector,
                recording = recordingFlags(workspace.recording, workspace.recordingRepository, settings.histogram),
                classpath = System.getProperty("java.class.path"),
                runMain = runMain,
                request = workspace.request,
            )

        val startedAt = Instant.now()
        val startNanos = System.nanoTime()
        val process =
            ProcessBuilder(command)
                .directory(workspace.dir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(workspace.log.toFile())
                .also { it.environment().putAll(env) }
                .start()
        val sampling = Sampling.of(process.pid())

        try {
            val finished = process.waitFor(settings.timeout.toMillis(), TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly().waitFor()
            }
            val wallSeconds = (System.nanoTime() - startNanos) / NANOS_PER_SECOND
            val memory = sampling.stop()

            val measurement =
                Measurement(
                    point = point,
                    repeat = repeat,
                    shape = shape,
                    activeProcessors = Runtime.getRuntime().availableProcessors(),
                    heapMb = heap,
                    predicted = predicted,
                    exitCode = process.exitValue(),
                    end = runEnd(finished, process.exitValue(), workspace.simulated),
                    wallSeconds = wallSeconds,
                    memory = memory,
                    peak = peakReport(workspace.peakMemory),
                    recording = readRecording(workspace.recording, workspace.recordingRepository, startedAt),
                    outputBytes = bytesUnder(workspace.outputDir),
                    stem = stem,
                )

            keep(settings.recordings, workspace.recording, measurement.stem)
            publishLog(workspace.log, log, measurement.end)
            return measurement
        } finally {
            if (process.isAlive) {
                process.destroyForcibly().waitFor()
            }
        }
    } finally {
        workspace.dir.toFile().deleteRecursively()
    }
}

/**
 * The command that runs [request] in a JVM of its own with the point's heap, collector and recording.
 * Each entry of [classpath] is made absolute, since that JVM starts in the workspace.
 */
fun runCommand(
    heapMb: Int,
    collector: Collector,
    recording: List<String>,
    classpath: String,
    runMain: String,
    request: Path,
): List<String> =
    buildList {
        add(Path.of(System.getProperty("java.home"), "bin", "java").toString())
        add("-Xmx${heapMb}m")
        add(EXIT_ON_OUT_OF_MEMORY)
        if (collector.flag.isNotEmpty()) {
            add(collector.flag)
        }
        addAll(recording)
        add("-cp")
        add(classpath.split(File.pathSeparator).joinToString(File.pathSeparator) { File(it).absolutePath })
        add(runMain)
        add(request.toString())
    }

private const val NANOS_PER_SECOND = 1e9

/** How much of a finished run's output is worth keeping; a run that failed or was killed keeps all of it. */
const val LOG_TAIL_LINES = 500

private fun publishLog(
    source: Path,
    log: Path,
    end: RunEnd,
) {
    if (!Files.isRegularFile(source)) {
        return
    }
    Files.createDirectories(log.toAbsolutePath().parent)

    if (end !is RunEnd.Finished) {
        Files.copy(source, log, StandardCopyOption.REPLACE_EXISTING)
        return
    }

    val tail = ArrayDeque<String>(LOG_TAIL_LINES)
    Files.lines(source).use { lines ->
        lines.forEach { line ->
            if (tail.size == LOG_TAIL_LINES) {
                tail.removeFirst()
            }
            tail.addLast(line)
        }
    }
    Files.write(log, tail)
}

private fun keep(
    recordings: Recordings,
    dump: Path,
    stem: String,
) {
    when (recordings) {
        Recordings.Discard -> {}
        is Recordings.Keep ->
            if (Files.isRegularFile(dump) && Files.size(dump) > 0) {
                Files.createDirectories(recordings.dir)
                Files.copy(dump, recordings.dir.resolve("$stem.jfr"), StandardCopyOption.REPLACE_EXISTING)
            }
    }
}

private fun runEnd(
    finished: Boolean,
    exitCode: Int,
    simulated: Path,
): RunEnd {
    if (!finished) {
        return RunEnd.TimedOut
    }

    val reason = exitReasonOf(exitCode)
    return if (reason == ExitReason.OK) cleanExit(simulated) else RunEnd.Exited(reason)
}

/** A clean exit is a finished run only with the seconds `simulate()` took; without them nothing says it returned. */
private fun cleanExit(simulated: Path): RunEnd =
    try {
        RunEnd.Finished(SdkJson.json.decodeFromString(Simulated.serializer(), Files.readString(simulated)).seconds)
    } catch (e: IOException) {
        RunEnd.Exited(ExitReason.UNKNOWN)
    } catch (e: IllegalArgumentException) {
        RunEnd.Exited(ExitReason.UNKNOWN)
    }

/** `/proc` is read where it exists; elsewhere the memory columns stay empty. */
private sealed interface Sampling {
    fun stop(): ProcessMemory

    class Proc(private val sampler: ProcSampler) : Sampling {
        override fun stop(): ProcessMemory {
            sampler.close()
            return ProcessMemory.Sampled(sampler.summary())
        }
    }

    data object None : Sampling {
        override fun stop(): ProcessMemory = ProcessMemory.Unsampled
    }

    companion object {
        fun of(pid: Long): Sampling =
            if (Files.isDirectory(Path.of("/proc", pid.toString()))) {
                Proc(ProcSampler.ofProcess(pid).also { it.start() })
            } else {
                None
            }
    }
}

private fun peakReport(file: Path): PeakMemory =
    try {
        peakMemoryOf(Files.readString(file))
    } catch (e: IOException) {
        PeakMemory.Unmeasured
    }

private fun bytesUnder(dir: Path): Long =
    if (Files.isDirectory(dir)) dir.walk().filter { Files.isRegularFile(it) }.sumOf { Files.size(it) } else 0L
