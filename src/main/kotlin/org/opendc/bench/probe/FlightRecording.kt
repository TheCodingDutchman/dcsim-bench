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

package org.opendc.bench.probe

import jdk.jfr.consumer.RecordedEvent
import jdk.jfr.consumer.RecordingFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import org.opendc.bench.legacysupport.componentOfOpendc2

private const val WRITER_THREAD_PREFIX = "org.opendc.trace.parquet."

/**
 * The JVM options that record into [dump] with the JDK's `profile` settings.
 * The chunks go to [repository], so that a killed JVM leaves them where [readRecording] finds them,
 * not in the system's temporary directory.
 */
fun recordingFlags(
    dump: Path,
    repository: Path,
    histogram: Boolean,
): List<String> {
    val options = mutableListOf("filename=${dump.toAbsolutePath()}", "settings=profile", "dumponexit=true")
    if (histogram) {
        options += "jdk.ObjectCountAfterGC#enabled=true"
    }

    return listOf(
        "-XX:FlightRecorderOptions:repository=${repository.toAbsolutePath()}",
        "-XX:StartFlightRecording:" + options.joinToString(","),
    )
}

fun readRecording(
    dump: Path,
    repository: Path,
    startedAt: Instant,
    opendc2: Boolean,
): RecordingReading {
    val fold = RecordingFold(startedAt, opendc2)
    if (Files.isRegularFile(dump) && fold.addFile(dump)) {
        return RecordingReading.Read(fold.summary())
    }

    val chunks = chunksIn(repository).count { fold.addFile(it) }
    return if (chunks == 0) RecordingReading.Absent else RecordingReading.Read(fold.summary())
}

/** Reads a dump that a run kept. The run's start is no longer known, so the times of the heap timeline mean nothing. */
fun readKeptRecording(file: Path, opendc2: Boolean): RecordingReading {
    val fold = RecordingFold(Instant.EPOCH, opendc2)
    return if (fold.addFile(file)) RecordingReading.Read(fold.summary()) else RecordingReading.Absent
}

sealed interface RecordingReading {
    data class Read(val summary: RecordingSummary) : RecordingReading

    data object Absent : RecordingReading
}

/**
 * @property histogramAtPeak Bytes by class after the fullest collection that counted objects; empty when none did.
 */
data class RecordingSummary(
    val heapAfterGc: List<HeapSample>,
    val gcPauseSeconds: Double,
    val gcCount: Int,
    val componentShares: Map<CodeComponent, Double>,
    val histogramAtPeak: List<ClassBytes>,
)

data class HeapSample(
    val tSeconds: Double,
    val usedMb: Double,
)

data class ClassBytes(
    val className: String,
    val count: Long,
    val bytes: Long,
)

enum class CodeComponent { LOADING, SIMULATING, COLLECTING, WRITING, OTHER }

/**
 * A sample on a parquet writer thread counts as writing, since the codec frames on it name no OpenDC package.
 * OpenDC names each writer thread after the `ParquetDataWriter` that owns it.
 */
fun componentOf(
    thread: String,
    frames: List<String>,
): CodeComponent =
    if (thread.startsWith(WRITER_THREAD_PREFIX)) {
        CodeComponent.WRITING
    } else {
        frames.map(::componentOfFrame).firstOrNull { it != CodeComponent.OTHER } ?: CodeComponent.OTHER
    }

private fun componentOfFrame(frame: String): CodeComponent =
    when {
        frame.startsWith("org.opendc.sdk.runner.telemetry.parquet.") -> CodeComponent.WRITING
        frame.startsWith("org.opendc.sdk.runner.telemetry.sink.ParquetSink") -> CodeComponent.WRITING
        frame.startsWith("org.opendc.sdk.runner.telemetry.") -> CodeComponent.COLLECTING
        frame.startsWith("org.opendc.trace.parquet.exporter.") -> CodeComponent.WRITING
        frame.startsWith("org.opendc.trace.") && "Writer" in frame -> CodeComponent.WRITING
        frame.startsWith("org.opendc.trace.") -> CodeComponent.LOADING
        frame.startsWith("org.opendc.sdk.model.workload.loader.") -> CodeComponent.LOADING
        frame.startsWith("org.opendc.simulator.") || frame.startsWith("org.opendc.sdk.runner.") -> CodeComponent.SIMULATING
        else -> CodeComponent.OTHER
    }

private fun chunksIn(repository: Path): List<Path> {
    if (!Files.isDirectory(repository)) {
        return emptyList()
    }
    return Files.walk(repository).use { paths ->
        paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jfr") }.sorted().toList()
    }
}

private class RecordingFold(private val startedAt: Instant, private val opendc2: Boolean = false) {
    private val heapAfterGc = mutableListOf<Pair<Int, HeapSample>>()
    private var gcPauseSeconds = 0.0
    private var gcCount = 0
    private val samples = CodeComponent.entries.associateWith { 0L }.toMutableMap()
    private val histograms = mutableMapOf<Int, MutableList<ClassBytes>>()

    fun addFile(file: Path): Boolean {
        val recording =
            try {
                RecordingFile(file)
            } catch (e: IOException) {
                return false
            }

        recording.use {
            try {
                while (it.hasMoreEvents()) {
                    add(it.readEvent())
                }
            } catch (e: IOException) {
                // A killed JVM cuts its last chunk short, which still counts up to the cut.
                return true
            }
        }
        return true
    }

    fun add(event: RecordedEvent) {
        when (event.eventType.name) {
            "jdk.GCHeapSummary" ->
                if (event.getString("when") == "After GC") {
                    heapAfterGc += event.getInt("gcId") to heapSample(event)
                }

            "jdk.GarbageCollection" -> {
                gcCount += 1
                gcPauseSeconds += event.getDuration("sumOfPauses").toNanos() / NANOS_PER_SECOND
            }

            "jdk.ExecutionSample" -> {
                val thread = event.getThread("sampledThread")?.javaName.orEmpty()
                val component =
                    if (opendc2) componentOfOpendc2(thread, frames(event)) else componentOf(thread, frames(event))
                samples[component] = samples.getValue(component) + 1
            }

            "jdk.ObjectCountAfterGC" ->
                histograms.getOrPut(event.getInt("gcId")) { mutableListOf() } +=
                    ClassBytes(event.getClass("objectClass").name, event.getLong("count"), event.getLong("totalSize"))
        }
    }

    fun summary(): RecordingSummary {
        val total = samples.values.sum().toDouble()
        val fullest = fullestCountedGcId()

        return RecordingSummary(
            heapAfterGc = heapAfterGc.map { it.second },
            gcPauseSeconds = gcPauseSeconds,
            gcCount = gcCount,
            componentShares = samples.mapValues { if (total == 0.0) 0.0 else it.value / total },
            histogramAtPeak = fullest?.let { histograms.getValue(it) }.orEmpty().sortedByDescending { it.bytes },
        )
    }

    private fun fullestCountedGcId(): Int? {
        val counted = heapAfterGc.filter { it.first in histograms }
        return counted.maxByOrNull { it.second.usedMb }?.first
            ?: histograms.maxByOrNull { it.value.sumOf(ClassBytes::bytes) }?.key
    }

    private fun heapSample(event: RecordedEvent): HeapSample {
        val seconds = Duration.between(startedAt, event.startTime).toNanos() / NANOS_PER_SECOND
        return HeapSample(seconds.coerceAtLeast(0.0), event.getLong("heapUsed") / BYTES_PER_MB)
    }

    private fun frames(event: RecordedEvent): List<String> =
        event.stackTrace?.frames.orEmpty().map { "${it.method.type.name}.${it.method.name}" }

    private companion object {
        const val NANOS_PER_SECOND = 1e9
        const val BYTES_PER_MB = 1024.0 * 1024.0
    }
}
