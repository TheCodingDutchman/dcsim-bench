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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridWorkload
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.launch.Recordings
import org.opendc.bench.launch.RunSettings
import org.opendc.bench.launch.StubRun
import org.opendc.bench.probe.CodeComponent
import org.opendc.bench.report.OutputFiles
import org.opendc.bench.report.SIMULATOR_FILE
import org.opendc.bench.run.Simulator
import org.opendc.bench.synthetic.SyntheticSweep
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.listDirectoryEntries

class MeasureTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `a measurement marks its output directory with its simulator`() {
        measure(job(grid(listOf(8))))

        assertEquals("OPENDC3", Files.readString(dir.resolve("out").resolve(SIMULATOR_FILE)))
    }

    @Test
    fun `components and histograms are rewritten from kept recordings`() {
        val out = dir.resolve("out")
        val kept = RunSettings(timeout = Duration.ofSeconds(30), histogram = false, recordings = Recordings.Keep(out.resolve("recordings")))
        measure(job(grid(listOf(8)), settings = kept))
        val components = out.resolve("components").listDirectoryEntries("*.csv").single()
        Files.delete(components)

        val rewritten = OutputFiles.rewriteFromRecordings(out.resolve("recordings"), out, Simulator.OPENDC3)

        assertEquals(1, rewritten)
        val lines = Files.readAllLines(components)
        assertEquals("component,share", lines.first())
        assertEquals(CodeComponent.entries.map { it.name }.toSet(), lines.drop(1).map { it.substringBefore(",") }.toSet())
    }

    @Test
    fun `rows are files of their own and the csv is their merge`() {
        val job = job(grid(hosts = listOf(8, 16)))
        measure(job)

        assertEquals(2, dir.resolve("out/rows").listDirectoryEntries().size)
        assertEquals(3, Files.readAllLines(dir.resolve("out/measurements.csv")).size)

        Files.delete(dir.resolve("out/measurements.csv"))
        assertEquals(0, measure(job))
        assertEquals(3, Files.readAllLines(dir.resolve("out/measurements.csv")).size, "a run that measures nothing still rebuilds the csv")
    }

    @Test
    fun `the work directory may live elsewhere and holds nothing afterwards`() {
        val work = dir.resolve("scratch")

        assertEquals(1, measure(job(grid(hosts = listOf(8)), work = work)))

        assertTrue(!Files.exists(dir.resolve("out/work")))
        assertTrue(!Files.exists(work) || work.listDirectoryEntries().isEmpty(), "the point's directory is removed once read")
    }

    @Test
    @EnabledOnOs(OS.LINUX)
    fun `cpu seconds are kept per thread name`() {
        measure(job(grid(hosts = listOf(8))))

        val cpu = dir.resolve("out/cpu").listDirectoryEntries().single()
        assertEquals("thread,group,cpu_s", Files.readAllLines(cpu).first())
    }

    @Test
    fun `measure writes one row per point and resumes`() {
        val job = job(grid(hosts = listOf(8)))

        assertEquals(1, measure(job))
        assertEquals(0, measure(job))
        assertEquals(2, Files.readAllLines(dir.resolve("out/measurements.csv")).size, "header and one row")
        assertEquals(1, dir.resolve("out/timeline").listDirectoryEntries().size)
        assertTrue(dir.resolve("out/logs").listDirectoryEntries().isNotEmpty())
    }

    @Test
    fun `two axes give a row per combination, flagged on the first host count at either heap`() {
        val grid = grid(hosts = listOf(8, 16), maxHeapMb = listOf(256, 128))

        assertEquals(4, measure(job(grid)))

        val lines = Files.readAllLines(dir.resolve("out/measurements.csv"))
        val rows = lines.drop(1).map { lines.first().split(',').zip(it.split(',')).toMap() }
        assertEquals(grid.points().map { it.id }.toSet(), rows.map { it.getValue("point") }.toSet())
        assertEquals(
            mapOf(("8" to "256") to "true", ("8" to "128") to "true", ("16" to "256") to "false", ("16" to "128") to "false"),
            rows.associate { (it.getValue("hosts") to it.getValue("heap_mb")) to it.getValue("reference") },
        )
    }

    @Test
    fun `only restricts to the named ids`() {
        val grid = grid(hosts = listOf(8, 16))
        val first = grid.points().first().id

        assertEquals(1, measure(job(grid, only = setOf(first))))
    }

    @Test
    fun `max points stops early`() {
        val grid = grid(hosts = listOf(8, 16))

        assertEquals(1, measure(job(grid, maxPoints = 1)))
        assertEquals(1, measure(job(grid, maxPoints = 1)))
        assertEquals(0, measure(job(grid, maxPoints = 1)))
    }

    @Test
    fun `a synthetic point runs on its generated trace, and the trace is gone afterwards`() {
        val sweep = SyntheticSweep(tasks = listOf(4), fragmentsPerTask = listOf(2), efficient = listOf(false, true))
        val grid = Grid(workloads = listOf(GridWorkload(name = "plane", synthetic = sweep)), hosts = listOf(8), maxHeapMb = listOf(256))
        val work = dir.resolve("scratch")

        assertEquals(2, measure(job(grid, work = work)))

        val lines = Files.readAllLines(dir.resolve("out/measurements.csv"))
        val rows = lines.drop(1).map { lines.first().split(',').zip(it.split(',')).toMap() }
        assertEquals(listOf("OK", "OK"), rows.map { it.getValue("exit_reason") }, "each run found its trace")
        assertEquals(setOf("plane-t4-f8", "plane-t4-f8-eff"), rows.map { it.getValue("trace") }.toSet())
        assertTrue(!Files.exists(work) || work.listDirectoryEntries().isEmpty(), "no generated trace is left")
    }

    @Test
    fun `an unreadable trace is reported before anything runs`() {
        val workloads = listOf(PointWorkload(name = "missing", path = "nowhere", efficient = false))

        val inventory = inventory(workloads, dir)

        assertTrue(inventory is Inventory.Broken, "$inventory")
        assertEquals("missing", (inventory as Inventory.Broken).trace)
    }

    private fun grid(
        hosts: List<Int>,
        maxHeapMb: List<Int> = listOf(256),
    ) = Grid(workloads = listOf(GridWorkload(name = "bb", path = "bitbrains-small")), hosts = hosts, maxHeapMb = maxHeapMb)

    private fun job(
        grid: Grid,
        only: Set<String> = emptySet(),
        maxPoints: Int = Int.MAX_VALUE,
        work: Path = dir.resolve("out/work"),
        settings: RunSettings = RunSettings(timeout = Duration.ofSeconds(30), histogram = false),
    ) = MeasureJob(
        grid = grid,
        tracesRoot = Fixtures.TRACES,
        out = dir.resolve("out"),
        work = work,
        settings = settings,
        only = only,
        maxPoints = maxPoints,
        runMain = StubRun::class.java.name,
    )
}
