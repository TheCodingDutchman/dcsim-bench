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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.Fixtures
import org.opendc.bench.grid.Collector
import org.opendc.bench.grid.GridCheckpoint
import org.opendc.bench.grid.GridFailure
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.GridPolicy
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.TableSet
import org.opendc.bench.probe.RecordingReading
import org.opendc.bench.probe.ThreadGroup
import org.opendc.bench.probe.recordingFlags
import org.opendc.bench.report.ProcessMemory
import org.opendc.bench.report.RunEnd
import org.opendc.bench.run.EXIT_ON_OUT_OF_MEMORY
import org.opendc.bench.run.EXIT_SIMULATION_ERROR
import org.opendc.bench.run.ExitReason
import org.opendc.bench.run.JVM_OUT_OF_MEMORY
import org.opendc.bench.run.PeakMemory
import org.opendc.bench.run.Simulator
import org.opendc.bench.trace.TraceShape
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class PointRunTest {
    @TempDir
    lateinit var dir: Path

    /** OpenDC 2 writes a tracking file of about 1 kB even when it simulates nothing. */
    private val moreThanARunWithoutTablesWrites = 10_000L

    private val shape = TraceShape(tasks = 50, fragments = 276_979, spanSeconds = 600.0)

    private val point =
        GridPoint(
            workload = PointWorkload(name = "bb", path = "bitbrains-small", efficient = false),
            hosts = 8,
            allocationPolicy = GridPolicy("mem", PrefabAllocationPolicySpec()),
            failureModel = GridFailure("nofail", NoFailureSpec),
            checkpointModel = GridCheckpoint("nockpt"),
            exportIntervalMinutes = 5,
            tables = TableSet.HOST_ONLY,
            sampleFraction = 1.0,
            seed = 0,
            collector = Collector.DEFAULT,
            maxHeapMb = 512,
            reference = true,
        )

    @Test
    fun `a clean run records wall, simulate seconds, the peak report and output bytes`() {
        val measurement = run()

        assertEquals(RunEnd.Finished(StubRun.SIMULATE_SECONDS), measurement.end)
        assertEquals(0, measurement.exitCode)
        assertEquals(StubRun.PEAK, measurement.peak)
        assertEquals(StubRun.OUTPUT_BYTES.toLong(), measurement.outputBytes)
        assertTrue(measurement.wallSeconds > 0.0)
        assertEquals(point, measurement.point)
        assertEquals(Runtime.getRuntime().availableProcessors(), measurement.activeProcessors, "the run sees the whole node")
        val recording = measurement.recording as RecordingReading.Read
        assertTrue(recording.summary.heapAfterGc.isNotEmpty())
        assertTrue(Files.exists(dir.resolve("logs/run.log")))
        assertFalse(Files.exists(dir.resolve("work")), "the workspace is removed once read")
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `memory is sampled on linux`() {
        val memory = run().memory as ProcessMemory.Sampled

        assertTrue(memory.summary.rssPeakMb > 0.0)
    }

    @Test
    fun `exit code three is an out of memory kill`() {
        val measurement = run(env = mapOf("STUB_EXIT" to JVM_OUT_OF_MEMORY.toString()))

        assertEquals(3, measurement.exitCode)
        assertEquals(RunEnd.Exited(ExitReason.OOM), measurement.end)
    }

    @Test
    fun `the point's heap is the heap of the run, so one too small for the run ends as out of memory`() {
        val measurement = run(point = point.copy(maxHeapMb = StubRun.HELD_MB / 2))

        assertEquals(JVM_OUT_OF_MEMORY, measurement.exitCode)
        assertEquals(RunEnd.Exited(ExitReason.OOM), measurement.end)
    }

    @Test
    fun `a simulation that threw is not a finished run`() {
        val measurement = run(env = mapOf("STUB_EXIT" to EXIT_SIMULATION_ERROR.toString()))

        assertEquals(RunEnd.Exited(ExitReason.SIMULATION_ERROR), measurement.end)
    }

    @Test
    fun `a clean exit without the simulated seconds is not a finished run`() {
        val measurement = run(env = mapOf("STUB_SIMULATED" to "0"))

        assertEquals(0, measurement.exitCode)
        assertEquals(RunEnd.Exited(ExitReason.UNKNOWN), measurement.end)
    }

    @Test
    fun `a finished run keeps the tail of its log, a killed run all of it`() {
        run(env = mapOf("STUB_LOG_LINES" to "3000"))
        val finished = Files.readAllLines(dir.resolve("logs/run.log"))
        assertTrue(finished.size <= LOG_TAIL_LINES, "${finished.size} lines kept of a finished run")
        assertEquals("stub log line 2999", finished.last())

        val killed =
            run(
                settings = RunSettings(timeout = Duration.ofSeconds(2), histogram = false),
                env = mapOf("STUB_LOG_LINES" to "3000", "STUB_SLEEP_MS" to "20000"),
            )
        assertEquals(RunEnd.TimedOut, killed.end)
        val whole = Files.readAllLines(dir.resolve("logs/run.log"))
        assertTrue(whole.size > LOG_TAIL_LINES, "${whole.size} lines kept of a killed run")
        assertTrue("stub log line 0" in whole, "the start of a killed run's log is what explains it")
    }

    @Test
    fun `the recording is kept under its stem when asked`() {
        val kept = dir.resolve("recordings")

        run(settings = RunSettings(timeout = Duration.ofSeconds(30), histogram = false, recordings = Recordings.Keep(kept)))

        assertTrue(Files.size(kept.resolve("${point.id}-1.jfr")) > 0, kept.toString())
        assertFalse(Files.exists(dir.resolve("work")), "keeping the recording does not keep the workspace")
    }

    @Test
    fun `the tables of a run are kept under its stem when asked`() {
        val kept = dir.resolve("output")
        val settings = RunSettings(timeout = Duration.ofSeconds(30), histogram = false, outputTables = OutputTables.Keep(kept))

        val measurement = run(settings = settings)

        val files = Files.walk(kept.resolve("${point.id}-1")).use { paths -> paths.filter { Files.isRegularFile(it) }.toList() }
        assertEquals(measurement.outputBytes, files.sumOf { Files.size(it) })
        assertFalse(Files.exists(dir.resolve("work")), "keeping the tables does not keep the workspace")
    }

    @Test
    fun `a run past its timeout is killed and recorded`() {
        val started = System.nanoTime()

        val measurement =
            run(settings = RunSettings(timeout = Duration.ofSeconds(3), histogram = false), env = mapOf("STUB_SLEEP_MS" to "20000"))

        assertEquals(RunEnd.TimedOut, measurement.end)
        assertTrue((System.nanoTime() - started) / 1e9 < 10.0, "the run was not killed in time")
        assertEquals(StubRun.OUTPUT_BYTES.toLong(), measurement.outputBytes, "the output a killed run wrote is counted")
        assertEquals(PeakMemory.Unmeasured, measurement.peak, "a killed run writes no peak report")
        if (OS.LINUX.isCurrentOs) {
            assertEquals(137, measurement.exitCode)
        }
        assertFalse(Files.exists(dir.resolve("work")), "the workspace is removed after a kill too")
    }

    @Test
    fun `the command runs the request from an absolute classpath with the point's flags and nothing more`() {
        val recording = recordingFlags(dir.resolve("r.jfr"), dir.resolve("jfr"), histogram = false)
        val request = dir.resolve("work/run.json")
        val classpath = listOf("lib${File.separator}a.jar", dir.resolve("b.jar").toString()).joinToString(File.pathSeparator)

        val command =
            runCommand(
                heapMb = 512,
                collector = Collector.SERIAL,
                recording = recording,
                classpath = classpath,
                runMain = Simulator.OPENDC3.runMain,
                request = request,
            )

        val flags = listOf("-Xmx512m", EXIT_ON_OUT_OF_MEMORY, "-XX:+UseSerialGC") + recording
        val absolute = listOf(File("lib", "a.jar").absolutePath, dir.resolve("b.jar").toString()).joinToString(File.pathSeparator)
        assertEquals(flags + listOf("-cp", absolute, Simulator.OPENDC3.runMain, request.toString()), command.drop(1))
    }

    @Test
    fun `the real run simulates a public trace in a JVM of its own`() {
        val measurement =
            run(settings = RunSettings(timeout = Duration.ofMinutes(2), histogram = false), runMain = Simulator.OPENDC3.runMain)

        assertTrue(measurement.end is RunEnd.Finished) { "${measurement.end}: ${Files.readString(dir.resolve("logs/run.log"))}" }
        assertTrue(measurement.outputBytes > 0)
        if (OS.LINUX.isCurrentOs) {
            assertTrue(measurement.peak is PeakMemory.Measured, measurement.peak.toString())
        }
    }

    @Test
    fun `the real run on OpenDC 2 simulates a public trace and writes its tables`() {
        val onOpendc2 = RunSettings(timeout = Duration.ofMinutes(2), histogram = false, simulator = Simulator.OPENDC2)

        val measurement = run(settings = onOpendc2, runMain = Simulator.OPENDC2.runMain)

        val log = Files.readAllLines(dir.resolve("logs/run.log"))
        assertTrue(measurement.end is RunEnd.Finished) { "${measurement.end}: $log" }
        assertEquals(Simulator.OPENDC2, measurement.simulator)
        assertTrue(measurement.outputBytes > moreThanARunWithoutTablesWrites, "${measurement.outputBytes} bytes hold no host table")
        assertEquals(emptyList<String>(), log.filter { "no unit of measure" in it }, "OpenDC 2 read a quantity without its unit")
        assertEquals(emptyList<String>(), log.filter { " INFO " in it }, "the log holds what OpenDC 2 prints for every task")
        if (OS.LINUX.isCurrentOs) {
            assertTrue(measurement.peak is PeakMemory.Measured, measurement.peak.toString())

            val threads = (measurement.memory as ProcessMemory.Sampled).summary
            val cpu = threads.cpuSeconds(Simulator.OPENDC2)
            assertTrue(cpu.getValue(ThreadGroup.SIMULATION) > 0.0, threads.cpuByThread.toString())
            assertTrue(cpu.getValue(ThreadGroup.WRITER) > 0.0, threads.cpuByThread.toString())
        }
    }

    @Test
    fun `on OpenDC 2 as on OpenDC 3, a task that asks for more memory than a host has fits no host`() {
        val threeTooLarge = point.copy(workload = PointWorkload(name = "solvinity", path = "solvinity_small", efficient = false))

        for (simulator in Simulator.entries) {
            val settings = RunSettings(timeout = Duration.ofMinutes(2), histogram = false, simulator = simulator)

            val measurement = run(settings = settings, runMain = simulator.runMain, point = threeTooLarge.copy(tables = TableSet.NONE))

            val log = Files.readAllLines(dir.resolve("logs/run.log"))
            assertTrue(measurement.end is RunEnd.Finished) { "${simulator.title}: ${measurement.end}: $log" }
            assertEquals(3, log.count { "does not fit" in it }, "${simulator.title}: $log")
        }
    }

    @Test
    fun `a run that cannot be prepared leaves no workspace behind`() {
        val fragmentsInParts = Files.createDirectories(dir.resolve("traces/bitbrains-small/fragments.parquet"))
        Files.copy(Fixtures.BITBRAINS_SMALL.resolve("tasks.parquet"), fragmentsInParts.resolveSibling("tasks.parquet"))
        val onOpendc2 = RunSettings(timeout = Duration.ofSeconds(30), histogram = false, simulator = Simulator.OPENDC2)

        assertThrows(IllegalArgumentException::class.java) { run(settings = onOpendc2, tracesRoot = dir.resolve("traces")) }

        assertFalse(Files.exists(dir.resolve("work")))
    }

    private fun run(
        settings: RunSettings = RunSettings(timeout = Duration.ofSeconds(30), histogram = false),
        runMain: String = StubRun::class.java.name,
        env: Map<String, String> = emptyMap(),
        point: GridPoint = this.point,
        tracesRoot: Path = Fixtures.TRACES,
    ) = runPoint(
        point = point,
        repeat = 1,
        shape = shape,
        tracesRoot = tracesRoot,
        workDir = dir.resolve("work"),
        settings = settings,
        log = dir.resolve("logs/run.log"),
        runMain = runMain,
        env = env,
    )
}
