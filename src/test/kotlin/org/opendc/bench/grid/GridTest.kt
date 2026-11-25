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

package org.opendc.bench.grid

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opendc.bench.synthetic.SyntheticSweep
import org.opendc.bench.synthetic.SyntheticTrace
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.scheduler.SchedulerPrefabSpec

class GridTest {
    private val surf = GridWorkload(name = "surf", path = "traces/surf")
    private val borg = GridWorkload(name = "borg", path = "traces/borg", hosts = listOf(1000, 4000, 16000))

    private val mem = GridPolicy("mem", PrefabAllocationPolicySpec())
    private val coreMem = GridPolicy("core-mem", PrefabAllocationPolicySpec(SchedulerPrefabSpec.CoreMem))
    private val nofail = GridFailure("nofail", NoFailureSpec)
    private val g5k = GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp))
    private val nockpt = GridCheckpoint("nockpt")
    private val hourly = GridCheckpoint("hourly", CheckpointModelSpec())

    private val grid =
        Grid(
            workloads = listOf(surf, borg),
            hosts = listOf(100, 500),
            allocationPolicies = listOf(mem, coreMem),
            failureModels = listOf(nofail, g5k),
            checkpointModels = listOf(nockpt, hourly),
            exportIntervalMinutes = listOf(5, 30),
            tables = listOf(TableSet.ALL, TableSet.NONE),
            sampleFractions = listOf(1.0, 0.5),
            seeds = listOf(0, 7),
            collectors = listOf(Collector.DEFAULT, Collector.SERIAL),
            maxHeapMb = listOf(4096, 1024, 256),
        )

    private val minimal = Grid(workloads = listOf(surf), hosts = listOf(100), maxHeapMb = listOf(1024))

    private val plane =
        GridWorkload(
            name = "plane",
            synthetic = SyntheticSweep(tasks = listOf(10, 100), fragments = listOf(1000), efficient = listOf(false, true)),
            hosts = listOf(4, 8),
        )

    @Test
    fun `every combination is a point exactly once`() {
        val points = grid.points()

        val workloadHostPairs = 2 + 3
        val twoValuesOnEightAxes = 256
        val heaps = 3
        assertEquals(workloadHostPairs * twoValuesOnEightAxes * heaps, points.size)
        assertEquals(points.size, points.toSet().size)
    }

    @Test
    fun `the heap varies fastest and the workload slowest, in the order of the grid file`() {
        val points = grid.points()
        val first = points.first()
        val axes =
            listOf<(GridPoint) -> Any>(
                { it.maxHeapMb },
                { it.collector },
                { it.seed },
                { it.sampleFraction },
                { it.tables },
                { it.exportIntervalMinutes },
                { it.checkpointModel },
                { it.failureModel },
                { it.allocationPolicy },
                { it.hosts },
                { it.workload },
            )

        val firstChange = axes.map { value -> points.indexOfFirst { value(it) != value(first) } }

        assertEquals(listOf(1, 3, 6, 12, 24, 48, 96, 192, 384, 768, 1536), firstChange)
        assertEquals(listOf(4096, 1024, 256), points.take(3).map { it.maxHeapMb })
    }

    @Test
    fun `the sizes of the other nine axes are listed in the order of the product`() {
        val sizes =
            listOf(
                "allocationPolicies" to 2,
                "failureModels" to 2,
                "checkpointModels" to 2,
                "exportIntervalMinutes" to 2,
                "tables" to 2,
                "sampleFractions" to 2,
                "seeds" to 2,
                "collectors" to 2,
                "maxHeapMb" to 3,
            )

        assertEquals(sizes, grid.axisSizes().toList())
        assertEquals(5, grid.workloadHostPairs(), "surf on the grid's two host counts and borg on its own three")
    }

    @Test
    fun `the grid's hosts reach every workload without its own`() {
        val hosts = grid.points().filter { it.workload.name == "surf" }.map { it.hosts }.distinct()

        assertEquals(listOf(100, 500), hosts)
    }

    @Test
    fun `a workload's own hosts replace the grid's`() {
        val hosts = grid.points().filter { it.workload.name == "borg" }.map { it.hosts }.distinct()

        assertEquals(listOf(1000, 4000, 16000), hosts)
    }

    @Test
    fun `a host count far too small for a trace is a point like any other`() {
        val starved = borg.copy(hosts = listOf(1))

        val points = minimal.copy(workloads = listOf(surf, starved), hosts = listOf(1, 100)).points()

        assertEquals(listOf("surf" to 1, "surf" to 100, "borg" to 1), points.map { it.workload.name to it.hosts })
    }

    @Test
    fun `an axis the grid leaves out has one default value`() {
        val point = minimal.points().single()

        assertEquals(mem, point.allocationPolicy)
        assertEquals(nofail, point.failureModel)
        assertEquals(nockpt, point.checkpointModel)
        assertEquals(5, point.exportIntervalMinutes)
        assertEquals(TableSet.ALL, point.tables)
        assertEquals(1.0, point.sampleFraction)
        assertEquals(0, point.seed)
        assertEquals(Collector.DEFAULT, point.collector)
    }

    @Test
    fun `an id names the eleven values of its point`() {
        val bitbrains = GridWorkload(name = "bitbrains-small", path = "traces/bitbrains-small")
        val default = minimal.copy(workloads = listOf(bitbrains), hosts = listOf(16), maxHeapMb = listOf(4096))

        assertEquals("bitbrains-small-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m", default.points().single().id)
        assertEquals("borg-h16000-core-mem-g5k-hourly-i30m-none-s0.5-seed7-serial-x256m", grid.points().last().id)
    }

    @Test
    fun `a scenario id is the id without the collector and the heap, which only shape the JVM`() {
        val last = grid.points().last()

        assertEquals("borg-h16000-core-mem-g5k-hourly-i30m-none-s0.5-seed7", last.scenarioId)
        assertEquals(grid.points().size / 6, grid.points().map { it.scenarioId }.distinct().size)
    }

    @Test
    fun `ids are unique and the same on every expansion`() {
        val first = grid.points().map { it.id }
        val second = grid.copy().points().map { it.id }

        assertEquals(first, second)
        assertEquals(first.size, first.toSet().size)
    }

    @Test
    fun `a value added to an axis keeps every id there was`() {
        val before = grid.points().map { it.id }.toSet()
        val grown =
            grid.copy(
                workloads = listOf(GridWorkload(name = "new", path = "traces/new")) + grid.workloads,
                hosts = listOf(50) + grid.hosts,
                allocationPolicies =
                    grid.allocationPolicies +
                        GridPolicy(
                            "mem-inv",
                            PrefabAllocationPolicySpec(SchedulerPrefabSpec.MemInv),
                        ),
                tables = listOf(TableSet.HOST_ONLY) + grid.tables,
                maxHeapMb = listOf(8192) + grid.maxHeapMb,
            )

        val after = grown.points().map { it.id }.toSet()

        assertTrue(after.containsAll(before), (before - after).take(3).toString())
        assertTrue(after.size > before.size)
    }

    @Test
    fun `the reference flag marks the first value of every axis but the workload and the heap`() {
        val flagged = grid.points().filter { it.reference }

        assertEquals(
            listOf("surf" to 100, "borg" to 1000).flatMap { (name, hosts) -> listOf(4096, 1024, 256).map { Triple(name, hosts, it) } },
            flagged.map { Triple(it.workload.name, it.hosts, it.maxHeapMb) },
            "the first host count of each workload, at every heap",
        )
        for (point in flagged) {
            assertEquals(listOf(mem, nofail, nockpt), listOf(point.allocationPolicy, point.failureModel, point.checkpointModel), point.id)
            assertEquals(
                listOf(5, TableSet.ALL, 1.0, 0, Collector.DEFAULT),
                point.run {
                    listOf(exportIntervalMinutes, tables, sampleFraction, seed, collector)
                },
            )
        }
    }

    @Test
    fun `an empty axis leaves no points`() {
        assertEquals(emptyList<GridPoint>(), grid.copy(workloads = emptyList()).points())
        assertEquals(emptyList<GridPoint>(), grid.copy(collectors = emptyList()).points())
        assertEquals(emptyList<GridPoint>(), grid.copy(maxHeapMb = emptyList()).points())
        assertEquals(emptyList<GridPoint>(), minimal.copy(hosts = emptyList()).points(), "a workload without any hosts")
    }

    @Test
    fun `a synthetic entry is a workload for each of its traces, each on every host count`() {
        val points = minimal.copy(workloads = listOf(surf, plane)).points()

        val traces = listOf("plane-t10-f1k", "plane-t10-f1k-eff", "plane-t100-f1k", "plane-t100-f1k-eff")
        assertEquals(listOf("surf" to 100) + traces.flatMap { listOf(it to 4, it to 8) }, points.map { it.workload.name to it.hosts })
    }

    @Test
    fun `a synthetic point reads the files of its trace with the loader its name says`() {
        val point = minimal.copy(workloads = listOf(plane)).points()[2]

        val trace = SyntheticTrace(entry = "plane", tasks = 10, fragments = 1000, efficient = true)
        assertEquals(PointWorkload(name = "plane-t10-f1k-eff", path = "plane-t10-f1k", efficient = true, synthetic = trace), point.workload)
    }

    @Test
    fun `each trace of a synthetic entry has reference points of its own`() {
        val flagged = minimal.copy(workloads = listOf(plane)).points().filter { it.reference }

        assertEquals(4, flagged.size)
        assertTrue(flagged.all { it.hosts == 4 })
    }

    @Test
    fun `the traces of a synthetic entry are counted without building them`() {
        val sweep = SyntheticSweep(tasks = (1..1000).toList(), fragmentsPerTask = (1..1000).toList())
        val wide = GridWorkload(name = "wide", synthetic = sweep)

        assertEquals(1_000_000L, minimal.copy(workloads = listOf(wide)).workloadHostPairs())
        assertEquals(3_000_000L, minimal.copy(workloads = listOf(wide), maxHeapMb = listOf(1, 2, 3)).pointCount())
    }

    @Test
    fun `the points are counted without expanding them`() {
        val thousand = (1..1000).toList()
        val huge = minimal.copy(hosts = thousand, exportIntervalMinutes = thousand, maxHeapMb = thousand)

        assertEquals(1_000_000_000L, huge.pointCount())
        assertEquals(grid.points().size.toLong(), grid.pointCount())
        assertEquals(0L, grid.copy(tables = emptyList()).pointCount())
    }
}
