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

import org.opendc.bench.probe.CodeComponent
import org.opendc.bench.probe.RecordingReading
import org.opendc.bench.probe.RecordingSummary
import org.opendc.bench.probe.ThreadGroup
import org.opendc.bench.probe.readKeptRecording
import org.opendc.bench.probe.threadGroupOf
import org.opendc.bench.run.PeakMemory
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.listDirectoryEntries

const val MEASUREMENTS_FILE = "measurements.csv"
const val ROWS_DIR = "rows"

private const val RECORDING_SUFFIX = ".jfr"

private const val SECONDS_PER_MINUTE = 60

/**
 * What a campaign leaves in its output directory.
 *
 * Each run writes its row as a file of its own under `rows/`, whole or not at all, so that jobs on
 * several nodes never share a file; `measurements.csv` is the merge of those files, rebuilt from
 * them. A cell is empty when that figure could not be measured.
 *
 * The series behind a row land in a directory per kind: `timeline/` holds resident memory and heap
 * after collection over time, `cpu/` seconds by thread name and group, `components/` the share of
 * Java samples by part of the run, and `histogram/` bytes by class.
 */
object OutputFiles {
    val COLUMNS =
        listOf(
            "point", "repeat", "reference", "trace", "tasks", "fragments", "span_s", "hosts", "allocation_policy",
            "failure_model", "checkpoint_model", "export_interval_s", "tables", "sample_fraction", "seed", "loader",
            "active_processors", "collector", "heap_mb", "predicted_heap_mb", "predicted_seconds", "exit_code",
            "exit_reason", "wall_s", "simulate_s", "cpu_total_s", "cpu_simulation_s", "cpu_writer_s", "cpu_gc_s",
            "cpu_jit_s", "cpu_other_s", "rss_peak_mb", "vm_hwm_mb", "heap_peak_used_mb", "heap_after_gc_peak_mb",
            "gc_pause_s", "gc_count", "output_bytes", "java_loading_share", "java_simulating_share",
            "java_exporting_share", "java_other_share",
        )

    val HEADER = COLUMNS.joinToString(",")

    fun row(measurement: Measurement): String = cells(measurement).joinToString(",")

    fun writeRow(
        dir: Path,
        measurement: Measurement,
    ) {
        val rows = dir.resolve(ROWS_DIR)
        Files.createDirectories(rows)

        val staging = rows.resolve("${measurement.stem}.csv.tmp")
        Files.writeString(staging, HEADER + "\n" + row(measurement) + "\n")
        Files.move(staging, rows.resolve("${measurement.stem}.csv"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** The `point#repeat` keys of every row file that holds a whole row. */
    fun doneKeys(dir: Path): Set<String> =
        rowFiles(dir)
            .map(::rowOf)
            .filter { it.isNotEmpty() }
            .map { "${it[0]}#${it[1]}" }
            .toSet()

    /** Rebuilds `measurements.csv` from the row files, whole or not at all. */
    fun mergeRows(dir: Path) {
        val lines = listOf(HEADER) + rowFiles(dir).map(::rowOf).filter { it.isNotEmpty() }.map { it.joinToString(",") }
        Files.createDirectories(dir)

        val staging = dir.resolve("$MEASUREMENTS_FILE.tmp")
        Files.write(staging, lines)
        Files.move(staging, dir.resolve(MEASUREMENTS_FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** Writes the series behind one run's row, leaving out each kind the run has nothing for. */
    fun writeSeries(
        dir: Path,
        measurement: Measurement,
    ) {
        val stem = measurement.stem
        val timeline = mutableListOf<String>()

        when (val memory = measurement.memory) {
            is ProcessMemory.Sampled -> {
                timeline += memory.summary.rss.map { "${it.tSeconds},rss,${it.rssMb}" }

                val threads = memory.summary.cpuByThread.entries.sortedByDescending { it.value }
                writeCsv(
                    dir.resolve("cpu/$stem.csv"),
                    "thread,group,cpu_s",
                    threads.map { "${it.key},${threadGroupOf(it.key).name},${it.value}" },
                )
            }
            ProcessMemory.Unsampled -> {}
        }

        when (val recording = measurement.recording) {
            is RecordingReading.Read -> {
                timeline += recording.summary.heapAfterGc.map { "${it.tSeconds},heap_after_gc,${it.usedMb}" }
                writeRecordingSeries(dir, stem, recording.summary)
            }
            RecordingReading.Absent -> {}
        }

        if (timeline.isNotEmpty()) {
            writeCsv(dir.resolve("timeline/$stem.csv"), "t_s,kind,mb", timeline)
        }
    }

    /**
     * Re-reads every `<stem>.jfr` a run kept under [recordings] and rewrites the `components/` and `histogram/` files
     * under [dir] from it, for when the reading has been corrected since the run; returns how many were read.
     */
    fun rewriteFromRecordings(
        recordings: Path,
        dir: Path,
    ): Int {
        if (!Files.isDirectory(recordings)) {
            return 0
        }

        val kept =
            Files.list(recordings).use { paths ->
                paths.filter { it.fileName.toString().endsWith(RECORDING_SUFFIX) }.sorted().toList()
            }

        return kept.count { file ->
            when (val reading = readKeptRecording(file)) {
                is RecordingReading.Read -> {
                    writeRecordingSeries(dir, file.fileName.toString().removeSuffix(RECORDING_SUFFIX), reading.summary)
                    true
                }
                RecordingReading.Absent -> false
            }
        }
    }

    private fun rowFiles(dir: Path): List<Path> {
        val rows = dir.resolve(ROWS_DIR)
        if (!Files.isDirectory(rows)) {
            return emptyList()
        }
        return rows.listDirectoryEntries("*.csv").sortedBy { it.fileName.toString() }
    }

    /** The cells of the row in [file], or none when the file is not a header and one whole row. */
    private fun rowOf(file: Path): List<String> {
        val lines = Files.readAllLines(file)
        if (lines.size < 2 || lines[0] != HEADER) {
            return emptyList()
        }

        val cells = lines[1].split(',')
        return if (cells.size == COLUMNS.size) cells else emptyList()
    }

    private fun writeRecordingSeries(
        dir: Path,
        stem: String,
        summary: RecordingSummary,
    ) {
        writeCsv(dir.resolve("components/$stem.csv"), "component,share", summary.componentShares.map { "${it.key.name},${it.value}" })

        if (summary.histogramAtPeak.isNotEmpty()) {
            writeCsv(
                dir.resolve("histogram/$stem.csv"),
                "class,count,bytes",
                summary.histogramAtPeak.map { "${it.className},${it.count},${it.bytes}" },
            )
        }
    }

    private fun writeCsv(
        file: Path,
        header: String,
        rows: List<String>,
    ) {
        Files.createDirectories(file.parent)
        Files.write(file, listOf(header) + rows)
    }

    /** One cell per entry of [COLUMNS], in their order. */
    private fun cells(m: Measurement): List<String> =
        listOf(
            m.point.id,
            m.repeat.toString(),
            m.point.reference.toString(),
            m.point.workload.name,
            m.shape.tasks.toString(),
            m.shape.fragments.toString(),
            m.shape.spanSeconds.cell(),
            m.point.hosts.toString(),
            m.point.allocationPolicy.name,
            m.point.failureModel.name,
            m.point.checkpointModel.name,
            (m.point.exportIntervalMinutes * SECONDS_PER_MINUTE).toString(),
            m.point.tables.name,
            m.point.sampleFraction.cell(),
            m.point.seed.toString(),
            if (m.point.workload.efficient) "efficient-trace" else "trace",
            m.activeProcessors.toString(),
            m.point.collector.name,
            m.point.maxHeapMb.toString(),
            m.predicted.peakMemoryMb.cell(),
            m.predicted.cpuSeconds.cell(),
            m.exitCode.toString(),
            m.end.label,
            m.wallSeconds.cell(),
            simulateCell(m.end),
        ) +
            cpuAndRssCells(m.memory) +
            peakCells(m.peak) +
            gcCells(m.recording) +
            m.outputBytes.toString() +
            javaShareCells(m.recording)

    private fun simulateCell(end: RunEnd): String =
        when (end) {
            is RunEnd.Finished -> end.simulateSeconds.cell()
            RunEnd.TimedOut, is RunEnd.Exited -> ""
        }

    /** `cpu_total_s`, the five `cpu_<group>_s` and `rss_peak_mb`. */
    private fun cpuAndRssCells(memory: ProcessMemory): List<String> =
        when (memory) {
            is ProcessMemory.Sampled -> {
                val cpu = memory.summary.cpuSeconds
                listOf(cpu.values.sum().cell()) +
                    listOf(ThreadGroup.SIMULATION, ThreadGroup.WRITER, ThreadGroup.GC, ThreadGroup.JIT, ThreadGroup.OTHER)
                        .map { cpu.getValue(it).cell() } +
                    memory.summary.rssPeakMb.cell()
            }
            ProcessMemory.Unsampled -> List(CPU_AND_RSS_CELLS) { "" }
        }

    /** `vm_hwm_mb` and `heap_peak_used_mb`. */
    private fun peakCells(peak: PeakMemory): List<String> =
        when (peak) {
            is PeakMemory.Measured -> listOf(peak.residentMb.cell(), peak.liveHeapMb.cell())
            PeakMemory.Unmeasured -> listOf("", "")
        }

    /** `heap_after_gc_peak_mb`, `gc_pause_s` and `gc_count`. */
    private fun gcCells(recording: RecordingReading): List<String> =
        when (recording) {
            is RecordingReading.Read ->
                listOf(
                    recording.summary.heapAfterGc.maxOfOrNull { it.usedMb }?.cell() ?: "",
                    recording.summary.gcPauseSeconds.cell(),
                    recording.summary.gcCount.toString(),
                )
            RecordingReading.Absent -> List(GC_CELLS) { "" }
        }

    /** Collecting and writing share the one `java_exporting_share` cell; `components/` keeps them apart. */
    private fun javaShareCells(recording: RecordingReading): List<String> =
        when (recording) {
            is RecordingReading.Read -> {
                val shares = recording.summary.componentShares
                listOf(
                    shares.getValue(CodeComponent.LOADING),
                    shares.getValue(CodeComponent.SIMULATING),
                    shares.getValue(CodeComponent.COLLECTING) + shares.getValue(CodeComponent.WRITING),
                    shares.getValue(CodeComponent.OTHER),
                ).map { it.cell() }
            }
            RecordingReading.Absent -> List(JAVA_SHARE_CELLS) { "" }
        }

    private fun Double.cell(): String = if (isNaN()) "" else toString()

    private const val CPU_AND_RSS_CELLS = 7
    private const val GC_CELLS = 3
    private const val JAVA_SHARE_CELLS = 4
}
