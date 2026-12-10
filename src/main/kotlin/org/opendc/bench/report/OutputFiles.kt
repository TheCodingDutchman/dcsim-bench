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
import org.opendc.bench.run.Simulator
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.listDirectoryEntries

const val MEASUREMENTS_FILE = "measurements.csv"
const val ROWS_DIR = "rows"
const val SIMULATOR_FILE = "simulator.txt"

private const val RECORDING_SUFFIX = ".jfr"
private const val SECONDS_PER_MINUTE = 60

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

    private const val CPU_AND_RSS_CELLS = 7
    private const val GC_CELLS = 3
    private const val JAVA_SHARE_CELLS = 4

    /**
     * Marks [dir] as the output directory of runs on [simulator].
     * A row does not name the simulator of its run, so a directory takes the runs of one simulator only.
     *
     * @throws IllegalArgumentException when [dir] is the output directory of the other simulator.
     */
    fun claim(
        dir: Path,
        simulator: Simulator,
    ) {
        requireTakesRunsOn(dir, simulator)

        val mark = dir.resolve(SIMULATOR_FILE)
        if (Files.exists(mark)) {
            return
        }
        Files.createDirectories(dir)

        // Jobs on several nodes mark a shared directory at the same moment, so each stages the mark under a name of its own.
        val staging = dir.resolve("$SIMULATOR_FILE.${UUID.randomUUID()}.tmp")
        Files.writeString(staging, simulator.name)
        Files.move(staging, mark, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** @throws IllegalArgumentException when [dir] is the output directory of the other simulator, or its mark names none. */
    fun requireTakesRunsOn(
        dir: Path,
        simulator: Simulator,
    ) {
        val held = simulatorOf(dir)

        require(held == null || held == simulator) {
            val change = if (held == Simulator.OPENDC2) "add" else "leave out"
            "$dir is an output directory for runs on ${held?.title}. To write to it, $change --opendc2."
        }
    }

    /**
     * The simulator that [dir] is the output directory of, or null when it is free for either.
     * Rows without a mark are from before the mark existed, when every run was on OpenDC 3.
     *
     * @throws IllegalArgumentException when the mark names no simulator.
     */
    fun simulatorOf(dir: Path): Simulator? {
        val mark = dir.resolve(SIMULATOR_FILE)
        if (!Files.isRegularFile(mark)) {
            return if (rowFiles(dir).isEmpty()) null else Simulator.OPENDC3
        }

        val name = Files.readString(mark).trim()
        return Simulator.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: throw IllegalArgumentException("$mark holds '$name', and must hold ${Simulator.entries.joinToString(" or ") { it.name }}")
    }

    fun row(measurement: Measurement): String = cells(measurement).joinToString(",")

    /** Each run's row gets a file of its own, written whole, since jobs on several nodes share the output directory. */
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

    fun doneKeys(dir: Path): Set<String> =
        rowFiles(dir)
            .map(::rowOf)
            .filter { it.isNotEmpty() }
            .map { "${it[0]}#${it[1]}" }
            .toSet()

    fun mergeRows(dir: Path) {
        val lines = listOf(HEADER) + rowFiles(dir).map(::rowOf).filter { it.isNotEmpty() }.map { it.joinToString(",") }
        Files.createDirectories(dir)

        val staging = dir.resolve("$MEASUREMENTS_FILE.tmp")
        Files.write(staging, lines)
        Files.move(staging, dir.resolve(MEASUREMENTS_FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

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
                    threads.map { "${it.key},${threadGroupOf(it.key, measurement.simulator).name},${it.value}" },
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
     * Rewrites the `components/` and `histogram/` files from the recordings kept under [recordings],
     * for when their reading has been corrected since the runs. Returns how many recordings were read.
     */
    fun rewriteFromRecordings(
        recordings: Path,
        dir: Path,
        simulator: Simulator,
    ): Int {
        if (!Files.isDirectory(recordings)) {
            return 0
        }

        val kept =
            Files.list(recordings).use { paths ->
                paths.filter { it.fileName.toString().endsWith(RECORDING_SUFFIX) }.sorted().toList()
            }

        return kept.count { file ->
            when (val reading = readKeptRecording(file, simulator)) {
                is RecordingReading.Read -> {
                    writeRecordingSeries(dir, file.fileName.toString().removeSuffix(RECORDING_SUFFIX), reading.summary)
                    true
                }
                RecordingReading.Absent -> false
            }
        }
    }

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
            loaderCell(m),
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
            cpuAndRssCells(m.memory, m.simulator) +
            peakCells(m.peak) +
            gcCells(m.recording) +
            m.outputBytes.toString() +
            javaShareCells(m.recording)

    /** OpenDC 2 has one loader, which also reads a trace made for the efficient loader. */
    private fun loaderCell(m: Measurement): String =
        if (m.point.workload.efficient && m.simulator == Simulator.OPENDC3) "efficient-trace" else "trace"

    private fun simulateCell(end: RunEnd): String =
        when (end) {
            is RunEnd.Finished -> end.simulateSeconds.cell()
            RunEnd.TimedOut, is RunEnd.Exited -> ""
        }

    private fun cpuAndRssCells(
        memory: ProcessMemory,
        simulator: Simulator,
    ): List<String> =
        when (memory) {
            is ProcessMemory.Sampled -> {
                val cpu = memory.summary.cpuSeconds(simulator)
                listOf(cpu.values.sum().cell()) +
                    listOf(ThreadGroup.SIMULATION, ThreadGroup.WRITER, ThreadGroup.GC, ThreadGroup.JIT, ThreadGroup.OTHER)
                        .map { cpu.getValue(it).cell() } +
                    memory.summary.rssPeakMb.cell()
            }
            ProcessMemory.Unsampled -> List(CPU_AND_RSS_CELLS) { "" }
        }

    private fun peakCells(peak: PeakMemory): List<String> =
        when (peak) {
            is PeakMemory.Measured -> listOf(peak.residentMb.cell(), peak.liveHeapMb.cell())
            PeakMemory.Unmeasured -> listOf("", "")
        }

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

    private fun rowFiles(dir: Path): List<Path> {
        val rows = dir.resolve(ROWS_DIR)
        if (!Files.isDirectory(rows)) {
            return emptyList()
        }
        return rows.listDirectoryEntries("*.csv").sortedBy { it.fileName.toString() }
    }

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
}
