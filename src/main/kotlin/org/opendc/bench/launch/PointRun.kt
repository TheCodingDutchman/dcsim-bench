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
import org.opendc.bench.run.Simulated
import org.opendc.bench.run.Simulator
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

const val LOG_TAIL_LINES = 500

private const val OPENDC2_CLASSPATH_PROPERTY = "org.opendc.bench.opendc2.classpath"

private const val OPENDC2_LIBRARIES_DIR = "lib-opendc2"

private const val NANOS_PER_SECOND = 1e9

/**
 * Runs [point] once in a JVM of its own, and measures that JVM from outside.
 * The run's output goes to the workspace, so that it does not touch the output directory while it is timed.
 * Afterwards [log] gets the last [LOG_TAIL_LINES] lines of a finished run, and every line of any other.
 */
fun runPoint(
    point: GridPoint,
    repeat: Int,
    shape: TraceShape,
    tracesRoot: Path,
    workDir: Path,
    settings: RunSettings,
    log: Path,
    runMain: String = settings.simulator.runMain,
    env: Map<String, String> = emptyMap(),
): Measurement {
    val simulator = settings.simulator

    try {
        val workspace = prepareWorkspace(point.scenario(), tracesRoot, workDir, simulator)
        val command =
            runCommand(
                heapMb = point.maxHeapMb,
                collector = point.collector,
                recording = recordingFlags(workspace.recording, workspace.recordingRepository, settings.histogram),
                classpath = classpathOf(simulator),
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
                    simulator = simulator,
                    shape = shape,
                    activeProcessors = Runtime.getRuntime().availableProcessors(),
                    predicted = shippedPrediction(point, shape),
                    exitCode = process.exitValue(),
                    end = runEnd(finished, process.exitValue(), workspace.simulated),
                    wallSeconds = wallSeconds,
                    memory = memory,
                    peak = peakReport(workspace.peakMemory),
                    recording = readRecording(workspace.recording, workspace.recordingRepository, startedAt, simulator),
                    outputBytes = bytesUnder(workspace.outputDir),
                )

            keep(settings.recordings, workspace.recording, measurement.stem)
            keep(settings.outputTables, workspace.outputDir, measurement.stem)
            publishLog(workspace.log, log, measurement.end)
            return measurement
        } finally {
            if (process.isAlive) {
                process.destroyForcibly().waitFor()
            }
        }
    } finally {
        workDir.toFile().deleteRecursively()
    }
}

/**
 * @property histogram Whether the recording counts objects after each collection, which costs a heap walk per collection.
 */
data class RunSettings(
    val timeout: Duration,
    val histogram: Boolean,
    val recordings: Recordings = Recordings.Discard,
    val simulator: Simulator = Simulator.OPENDC3,
    val outputTables: OutputTables = OutputTables.Discard,
)

sealed interface Recordings {
    data object Discard : Recordings

    /** Copies each run's dump, when the JVM wrote one, to `<dir>/<stem>.jfr`. */
    data class Keep(val dir: Path) : Recordings
}

sealed interface OutputTables {
    data object Discard : OutputTables

    data class Keep(val dir: Path) : OutputTables
}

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

/**
 * A run on OpenDC 3 shares the class path of the profiler. A run on OpenDC 2 has the libraries of OpenDC 2 in place of the SDK.
 *
 * @throws IllegalStateException when the libraries of OpenDC 2 are not where the installed tool keeps them.
 */
fun classpathOf(simulator: Simulator): String =
    when (simulator) {
        Simulator.OPENDC3 -> System.getProperty("java.class.path")
        Simulator.OPENDC2 -> System.getProperty(OPENDC2_CLASSPATH_PROPERTY) ?: installedOpendc2Classpath()
    }

fun requireLibrariesOf(simulator: Simulator) {
    classpathOf(simulator)
}

/** The installed tool keeps the libraries of OpenDC 2 in a directory beside the one that holds its own jar. */
private fun installedOpendc2Classpath(): String {
    val ownJar = File(Simulator::class.java.protectionDomain.codeSource.location.toURI())
    val libraries = ownJar.parentFile.resolveSibling(OPENDC2_LIBRARIES_DIR)
    check(libraries.isDirectory) {
        "The libraries of OpenDC 2 are not at $libraries: " +
            "run the installed dcsim-bench, or name the class path of an OpenDC 2 run with -D$OPENDC2_CLASSPATH_PROPERTY"
    }

    return listOf(ownJar.path, libraries.resolve("*").path).joinToString(File.pathSeparator)
}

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

private fun cleanExit(simulated: Path): RunEnd =
    try {
        RunEnd.Finished(SdkJson.json.decodeFromString(Simulated.serializer(), Files.readString(simulated)).seconds)
    } catch (e: IOException) {
        RunEnd.Exited(ExitReason.UNKNOWN)
    } catch (e: IllegalArgumentException) {
        RunEnd.Exited(ExitReason.UNKNOWN)
    }

private fun peakReport(file: Path): PeakMemory =
    try {
        peakMemoryOf(Files.readString(file))
    } catch (e: IOException) {
        PeakMemory.Unmeasured
    }

private fun bytesUnder(dir: Path): Long =
    if (Files.isDirectory(dir)) dir.walk().filter { Files.isRegularFile(it) }.sumOf { Files.size(it) } else 0L

private fun keep(
    outputTables: OutputTables,
    written: Path,
    stem: String,
) {
    when (outputTables) {
        OutputTables.Discard -> {}
        is OutputTables.Keep ->
            if (Files.isDirectory(written)) {
                val kept = outputTables.dir.resolve(stem).toFile()
                kept.deleteRecursively()
                written.toFile().copyRecursively(kept)
            }
    }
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
