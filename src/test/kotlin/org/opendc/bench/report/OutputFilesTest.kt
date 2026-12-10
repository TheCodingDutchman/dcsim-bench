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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.grid.Collector
import org.opendc.bench.grid.GridCheckpoint
import org.opendc.bench.grid.GridFailure
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.GridPolicy
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.Prediction
import org.opendc.bench.grid.TableSet
import org.opendc.bench.probe.ClassBytes
import org.opendc.bench.probe.CodeComponent
import org.opendc.bench.probe.HeapSample
import org.opendc.bench.probe.ProcSummary
import org.opendc.bench.probe.RecordingReading
import org.opendc.bench.probe.RecordingSummary
import org.opendc.bench.probe.RssSample
import org.opendc.bench.run.ExitReason
import org.opendc.bench.run.PeakMemory
import org.opendc.bench.run.Simulator
import org.opendc.bench.trace.TraceShape
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.scheduler.SchedulerPrefabSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries

class OutputFilesTest {
    @TempDir
    lateinit var dir: Path

    private val point =
        GridPoint(
            workload = PointWorkload(name = "surf", path = "traces/surf", efficient = false),
            hosts = 8,
            allocationPolicy = GridPolicy("core-mem", PrefabAllocationPolicySpec(SchedulerPrefabSpec.CoreMem)),
            failureModel = GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp)),
            checkpointModel = GridCheckpoint("hourly", CheckpointModelSpec()),
            exportIntervalMinutes = 5,
            tables = TableSet.ALL,
            sampleFraction = 1.0,
            seed = 3,
            collector = Collector.DEFAULT,
            maxHeapMb = 512,
            reference = true,
        )

    private val sampled =
        ProcessMemory.Sampled(
            ProcSummary(
                rss = listOf(RssSample(0.0, 100.0), RssSample(1.0, 300.0)),
                cpuByThread =
                    mapOf(
                        "ForkJoinPool-1-" to 1.0,
                        "org.opendc.trac" to 1.0,
                        "GC Thread#0" to 1.0,
                        "C2 CompilerThre" to 1.0,
                        "main" to 1.0,
                    ),
                rssPeakMb = 300.0,
            ),
        )

    @Test
    fun `the header is the one the plots read`() {
        assertEquals(
            "point,repeat,reference,trace,tasks,fragments,span_s,hosts,allocation_policy,failure_model,checkpoint_model," +
                "export_interval_s,tables,sample_fraction,seed,loader,active_processors,collector,heap_mb,predicted_heap_mb," +
                "predicted_seconds,exit_code,exit_reason,wall_s,simulate_s," +
                "cpu_total_s,cpu_simulation_s,cpu_writer_s,cpu_gc_s,cpu_jit_s,cpu_other_s,rss_peak_mb," +
                "vm_hwm_mb,heap_peak_used_mb,heap_after_gc_peak_mb,gc_pause_s,gc_count,output_bytes," +
                "java_loading_share,java_simulating_share,java_exporting_share,java_other_share",
            OutputFiles.HEADER,
        )
    }

    @Test
    fun `a row has one cell per header column`() {
        assertEquals(OutputFiles.COLUMNS.size, OutputFiles.row(measurement()).split(',').size)
    }

    @Test
    fun `a row names its point's entries, and carries its heap and its place on the reference slice`() {
        val cells = cells(measurement())

        assertEquals("surf-h8-core-mem-g5k-hourly-i5m-all-s1.0-seed3-default-x512m", cells.getValue("point"))
        assertEquals("3", cells.getValue("seed"))
        assertEquals("surf", cells.getValue("trace"))
        assertEquals("core-mem", cells.getValue("allocation_policy"))
        assertEquals("g5k", cells.getValue("failure_model"))
        assertEquals("hourly", cells.getValue("checkpoint_model"))
        assertEquals("512", cells.getValue("heap_mb"))
        assertEquals("true", cells.getValue("reference"))
        assertEquals("false", cells(measurement(point = point.copy(reference = false))).getValue("reference"))
    }

    @Test
    fun `the loader of a row is the one that read the trace, and OpenDC 2 has only one`() {
        val efficient = point.copy(workload = point.workload.copy(efficient = true))

        assertEquals("trace", cells(measurement()).getValue("loader"))
        assertEquals("efficient-trace", cells(measurement(point = efficient)).getValue("loader"))
        assertEquals("trace", cells(measurement(point = efficient, simulator = Simulator.OPENDC2)).getValue("loader"))
    }

    @Test
    fun `the simulation CPU of a row is that of the thread its simulator simulates on`() {
        val threads = ProcSummary(rss = emptyList(), cpuByThread = mapOf("ForkJoinPool-1-" to 2.0, "java" to 3.0), rssPeakMb = 0.0)
        val memory = ProcessMemory.Sampled(threads)

        assertEquals("2.0", cells(measurement(memory = memory)).getValue("cpu_simulation_s"))
        assertEquals("3.0", cells(measurement(memory = memory, simulator = Simulator.OPENDC2)).getValue("cpu_simulation_s"))
    }

    @Test
    fun `a row carries the exit reason and the measured peaks`() {
        val cells = cells(measurement())

        assertEquals("OK", cells.getValue("exit_reason"))
        assertEquals("300.0", cells.getValue("rss_peak_mb"))
        assertEquals("120.0", cells.getValue("heap_after_gc_peak_mb"))
    }

    @Test
    fun `a finished run fills its simulate seconds, and any other end leaves them empty`() {
        assertEquals("9.5", cells(measurement()).getValue("simulate_s"))
        assertEquals("", cells(measurement(end = RunEnd.TimedOut)).getValue("simulate_s"))
        assertEquals("", cells(measurement(end = RunEnd.Exited(ExitReason.UNKNOWN))).getValue("simulate_s"))
    }

    @Test
    fun `a failure and a kill print their own reasons`() {
        assertEquals("SIMULATION_ERROR", cells(measurement(end = RunEnd.Exited(ExitReason.SIMULATION_ERROR))).getValue("exit_reason"))
        assertEquals("TIMEOUT", cells(measurement(end = RunEnd.TimedOut)).getValue("exit_reason"))
        assertEquals("OOM", cells(measurement(end = RunEnd.Exited(ExitReason.OOM))).getValue("exit_reason"))
    }

    @Test
    fun `unsampled memory leaves its cells empty`() {
        val unmeasured = measurement(memory = ProcessMemory.Unsampled, peak = PeakMemory.Unmeasured, recording = RecordingReading.Absent)

        val cells = cells(unmeasured)

        for (column in listOf("rss_peak_mb", "cpu_total_s", "vm_hwm_mb", "heap_peak_used_mb", "heap_after_gc_peak_mb", "gc_count")) {
            assertEquals("", cells.getValue(column), column)
        }
        assertEquals("12.5", cells.getValue("wall_s"))
    }

    @Test
    fun `the row keeps collecting and writing as one exporting share`() {
        val shares =
            mapOf(
                CodeComponent.LOADING to 0.125,
                CodeComponent.SIMULATING to 0.5,
                CodeComponent.COLLECTING to 0.125,
                CodeComponent.WRITING to 0.25,
                CodeComponent.OTHER to 0.0,
            )
        val summary = recording().summary.copy(componentShares = shares)

        val cells = cells(measurement(recording = RecordingReading.Read(summary)))

        assertEquals("0.375", cells.getValue("java_exporting_share"))
        assertEquals("0.5", cells.getValue("java_simulating_share"))
        assertEquals(OutputFiles.COLUMNS.size, cells.size)
    }

    @Test
    fun `each run gets a row file of its own, and the merged csv is rebuilt from them`() {
        OutputFiles.writeRow(dir, measurement(repeat = 1))
        OutputFiles.writeRow(dir, measurement(repeat = 2))

        val halfWrittenRow = dir.resolve("rows/${point.id}-3.csv.tmp")
        Files.writeString(halfWrittenRow, "${point.id},3,surf")

        assertEquals(setOf("${point.id}#1", "${point.id}#2"), OutputFiles.doneKeys(dir))
        assertEquals(emptySet<String>(), OutputFiles.doneKeys(dir.resolve("absent")))
        val rowFile = Files.readAllLines(dir.resolve("rows/${point.id}-1.csv"))
        assertEquals(listOf(OutputFiles.HEADER, OutputFiles.row(measurement(repeat = 1))), rowFile)

        OutputFiles.mergeRows(dir)

        val merged = Files.readAllLines(dir.resolve(MEASUREMENTS_FILE))
        assertEquals(OutputFiles.HEADER, merged.first())
        assertEquals(listOf("1", "2"), merged.drop(1).map { it.split(',')[1] })
    }

    @Test
    fun `a directory takes the runs of one simulator, and says which`() {
        assertNull(OutputFiles.simulatorOf(dir))

        OutputFiles.claim(dir, Simulator.OPENDC2)
        OutputFiles.claim(dir, Simulator.OPENDC2)

        assertEquals(Simulator.OPENDC2, OutputFiles.simulatorOf(dir))
        assertEquals("OPENDC2", Files.readString(dir.resolve(SIMULATOR_FILE)))
        assertEquals(listOf(SIMULATOR_FILE), dir.listDirectoryEntries().map { it.fileName.toString() })
        assertThrows(IllegalArgumentException::class.java) { OutputFiles.claim(dir, Simulator.OPENDC3) }
    }

    @Test
    @EnabledOnOs(OS.LINUX, OS.MAC)
    fun `the mark is as readable as any other output file, for a directory that a team shares`() {
        OutputFiles.claim(dir, Simulator.OPENDC2)
        OutputFiles.writeRow(dir, measurement())

        val row = dir.resolve(ROWS_DIR).listDirectoryEntries().single()
        assertEquals(Files.getPosixFilePermissions(row), Files.getPosixFilePermissions(dir.resolve(SIMULATOR_FILE)))
    }

    @Test
    fun `a mark written by hand is read in any case, and one that names no simulator is refused with its content`() {
        Files.writeString(dir.resolve(SIMULATOR_FILE), "opendc2\n")
        assertEquals(Simulator.OPENDC2, OutputFiles.simulatorOf(dir))

        Files.writeString(dir.resolve(SIMULATOR_FILE), "OpenDC 2")
        val refused = assertThrows(IllegalArgumentException::class.java) { OutputFiles.simulatorOf(dir) }

        val message = refused.message.orEmpty()
        assertTrue(SIMULATOR_FILE in message && "'OpenDC 2'" in message && "OPENDC3 or OPENDC2" in message, message)
    }

    @Test
    fun `rows from before the mark existed are runs on OpenDC 3`() {
        OutputFiles.writeRow(dir, measurement())

        assertEquals(Simulator.OPENDC3, OutputFiles.simulatorOf(dir))
        assertThrows(IllegalArgumentException::class.java) { OutputFiles.claim(dir, Simulator.OPENDC2) }
    }

    @Test
    fun `a rerun of a key replaces its row file`() {
        OutputFiles.writeRow(dir, measurement(repeat = 1))
        OutputFiles.writeRow(dir, measurement(repeat = 1))

        assertEquals(1, dir.resolve("rows").listDirectoryEntries().size)
    }

    @Test
    fun `the series of a run land under their kind`() {
        OutputFiles.writeSeries(dir, measurement(recording = recording(listOf(ClassBytes("int[]", 10, 4096)))))
        val stem = "${point.id}-1"

        assertTrue(dir.resolve("timeline/$stem.csv").exists())
        assertTrue(dir.resolve("cpu/$stem.csv").exists())
        assertTrue(dir.resolve("components/$stem.csv").exists())
        assertTrue(dir.resolve("histogram/$stem.csv").exists())

        assertEquals("thread,group,cpu_s", Files.readAllLines(dir.resolve("cpu/$stem.csv")).first())
        assertEquals("t_s,kind,mb", Files.readAllLines(dir.resolve("timeline/$stem.csv")).first())
        assertEquals(5, Files.readAllLines(dir.resolve("timeline/$stem.csv")).size, "header, two rss samples, two heap samples")
    }

    @Test
    fun `an empty histogram writes no file`() {
        OutputFiles.writeSeries(dir, measurement())

        assertFalse(dir.resolve("histogram/${point.id}-1.csv").exists())
    }

    private fun recording(histogram: List<ClassBytes> = emptyList()) =
        RecordingReading.Read(
            RecordingSummary(
                heapAfterGc = listOf(HeapSample(0.5, 80.0), HeapSample(1.5, 120.0)),
                gcPauseSeconds = 0.2,
                gcCount = 3,
                componentShares = CodeComponent.entries.associateWith { 0.25 },
                histogramAtPeak = histogram,
            ),
        )

    private fun measurement(
        memory: ProcessMemory = sampled,
        peak: PeakMemory = PeakMemory.Measured(residentMb = 310.0, liveHeapMb = 130.0),
        recording: RecordingReading = recording(),
        repeat: Int = 1,
        end: RunEnd = RunEnd.Finished(simulateSeconds = 9.5),
        point: GridPoint = this.point,
        simulator: Simulator = Simulator.OPENDC3,
    ) = Measurement(
        point = point,
        repeat = repeat,
        simulator = simulator,
        shape = TraceShape(tasks = 50, fragments = 1000, spanSeconds = 600.0),
        activeProcessors = 2,
        predicted = Prediction(peakMemoryMb = 200.0, cpuSeconds = 30.0),
        exitCode = 0,
        end = end,
        wallSeconds = 12.5,
        memory = memory,
        peak = peak,
        recording = recording,
        outputBytes = 4096,
    )

    private fun cells(measurement: Measurement): Map<String, String> =
        OutputFiles.HEADER.split(',').zip(OutputFiles.row(measurement).split(',')).toMap()
}
