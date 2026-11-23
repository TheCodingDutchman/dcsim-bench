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
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.synthetic.SyntheticSweep
import org.opendc.bench.trace.TraceReading
import org.opendc.bench.trace.inspectTrace
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.dsl.hours
import org.opendc.sdk.model.dsl.minutes
import org.opendc.sdk.model.failure.ConstantDistributionSpec
import org.opendc.sdk.model.failure.CustomFailureSpec
import org.opendc.sdk.model.failure.ExponentialDistributionSpec
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.failure.TraceBasedFailureSpec
import org.opendc.sdk.model.failure.UniformDistributionSpec
import org.opendc.sdk.model.resource.UriReference
import org.opendc.sdk.model.scheduler.ComputeHostFilterSpec
import org.opendc.sdk.model.scheduler.CoreRamWeigherSpec
import org.opendc.sdk.model.scheduler.FilterAllocationPolicySpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.scheduler.RamFilterSpec
import org.opendc.sdk.model.scheduler.SchedulerPrefabSpec
import java.nio.file.Files
import java.nio.file.Path

/**
 * A grid file is written by hand and decides hours of runs, so a slip in it has to come back as a
 * plain message before anything runs, never as a default that is measured in its place.
 */
class GridFileTest {
    @TempDir
    lateinit var dir: Path

    private val coreMem = PrefabAllocationPolicySpec(SchedulerPrefabSpec.CoreMem)
    private val g5k = PrefabFailureSpec(FailurePrefabSpec.G5k06Exp)
    private val weibull = PrefabFailureSpec(FailurePrefabSpec.G5k06Wbl)

    private val valid =
        Grid(
            workloads = listOf(GridWorkload("surf", "traces/surf"), GridWorkload("borg", "traces/borg", hosts = listOf(1000))),
            hosts = listOf(100, 500),
            allocationPolicies = listOf(GridPolicy("mem", PrefabAllocationPolicySpec()), GridPolicy("core-mem", coreMem)),
            failureModels = listOf(GridFailure("nofail", NoFailureSpec), GridFailure("g5k", g5k)),
            checkpointModels = listOf(GridCheckpoint("nockpt"), GridCheckpoint("hourly", CheckpointModelSpec())),
            maxHeapMb = listOf(4096, 1024),
        )

    private fun read(text: String): GridReading {
        val file = dir.resolve("grid.json")
        Files.writeString(file, text)
        return readGrid(file)
    }

    private fun gridOf(text: String): Grid =
        when (val reading = read(text)) {
            is GridReading.Read -> reading.grid
            is GridReading.Rejected -> fail("rejected: ${reading.problems}")
        }

    private fun problemsOf(text: String): List<String> =
        when (val reading = read(text)) {
            is GridReading.Read -> fail("read as ${reading.grid}")
            is GridReading.Rejected -> reading.problems
        }

    /** The file with [axes] added to the three keys every grid needs. */
    private fun fileWith(axes: String): String =
        """{ "workloads": [{ "name": "t", "path": "p" }], "hosts": [8], "maxHeapMb": [1024], $axes }"""

    private fun assertProblem(
        grid: Grid,
        vararg parts: String,
    ) {
        val problems = grid.problems()
        assertTrue(problems.any { problem -> parts.all { it in problem } }, "no problem names ${parts.toList()}: $problems")
    }

    @Test
    fun `a file with workloads, hosts and heaps reads, with one value on every other axis`() {
        val grid = gridOf("""{ "workloads": [{ "name": "t", "path": "p" }], "hosts": [8], "maxHeapMb": [1024] }""")

        assertEquals(Grid(workloads = listOf(GridWorkload("t", "p")), hosts = listOf(8), maxHeapMb = listOf(1024)), grid)
        assertEquals(1, grid.points().size)
    }

    @Test
    fun `allocation policies read as an OpenDC experiment writes them`() {
        val grid =
            gridOf(
                fileWith(
                    """
                    "allocationPolicies": [
                      { "name": "core-mem", "spec": { "type": "prefab", "prefabName": "CoreMem" } },
                      { "name": "packed", "spec": {
                        "type": "filter",
                        "filters": [{ "type": "compute" }, { "type": "ram", "allocationRatio": 1.5 }],
                        "weighers": [{ "type": "coreRam", "multiplier": 2.0 }]
                      } }
                    ]
                    """,
                ),
            )

        val packed = FilterAllocationPolicySpec(listOf(ComputeHostFilterSpec, RamFilterSpec(1.5)), listOf(CoreRamWeigherSpec(2.0)))
        assertEquals(listOf(GridPolicy("core-mem", coreMem), GridPolicy("packed", packed)), grid.allocationPolicies)
    }

    @Test
    fun `failure models read as an OpenDC experiment writes them`() {
        val grid =
            gridOf(
                fileWith(
                    """
                    "failureModels": [
                      { "name": "nofail", "spec": { "type": "none" } },
                      { "name": "g5k", "spec": { "type": "prefab", "prefabName": "G5k06Exp" } },
                      { "name": "daily", "spec": {
                        "type": "custom",
                        "interArrival": { "type": "exponential", "mean": 24.0 },
                        "duration": { "type": "constant", "value": 1.0 },
                        "hostFraction": { "type": "uniform", "upper": 0.5, "lower": 0.1 }
                      } },
                      { "name": "replayed", "spec": {
                        "type": "trace",
                        "source": { "type": "uri", "uri": "failures/replayed.parquet" },
                        "startPoint": 0.5,
                        "repeat": false
                      } }
                    ]
                    """,
                ),
            )

        val daily =
            CustomFailureSpec(
                interArrival = ExponentialDistributionSpec(24.0),
                duration = ConstantDistributionSpec(1.0),
                hostFraction = UniformDistributionSpec(upper = 0.5, lower = 0.1),
            )
        val replayed = TraceBasedFailureSpec(UriReference("failures/replayed.parquet"), startPoint = 0.5, repeat = false)
        assertEquals(
            listOf(
                GridFailure("nofail", NoFailureSpec),
                GridFailure("g5k", g5k),
                GridFailure("daily", daily),
                GridFailure("replayed", replayed),
            ),
            grid.failureModels,
        )
    }

    @Test
    fun `a checkpoint model reads its times with their units, and an entry without a spec is no checkpointing`() {
        val grid =
            gridOf(
                fileWith(
                    """
                    "checkpointModels": [
                      { "name": "nockpt" },
                      { "name": "hourly", "spec": { "interval": "1 hours", "duration": "5 minutes" } }
                    ]
                    """,
                ),
            )

        val hourly = CheckpointModelSpec(interval = 1.hours, duration = 5.minutes)
        assertEquals(listOf(GridCheckpoint("nockpt", spec = null), GridCheckpoint("hourly", hourly)), grid.checkpointModels)
    }

    @Test
    fun `a spec reads with its type key anywhere`() {
        val grid =
            gridOf(fileWith(""""allocationPolicies": [{ "name": "core-mem", "spec": { "prefabName": "CoreMem", "type": "prefab" } }]"""))

        assertEquals(listOf(GridPolicy("core-mem", coreMem)), grid.allocationPolicies)
    }

    @Test
    fun `a key the grid does not have is rejected`() {
        val problems = problemsOf(fileWith(""""heapFactors": [1.0, 2.0]"""))

        assertTrue("heapFactors" in problems.single(), problems.toString())
        assertTrue("\n" !in problems.single(), "the message is one line")
    }

    @Test
    fun `a key a spec does not have is rejected, where OpenDC would run its default`() {
        val problems =
            problemsOf(fileWith(""""allocationPolicies": [{ "name": "core-mem", "spec": { "type": "prefab", "scheduler": "CoreMem" } }]"""))

        assertTrue("scheduler" in problems.single(), problems.toString())
        assertTrue("\n" !in problems.single(), "the message is one line")
    }

    @Test
    fun `a spec of a type OpenDC does not have is rejected with the spec, the one thing that tells where it is`() {
        val problems =
            problemsOf(fileWith(""""allocationPolicies": [{ "name": "mem", "spec": { "type": "Prefab", "prefabName": "Mem" } }]"""))

        assertEquals("""a spec has an unknown or missing "type": {"type":"Prefab","prefabName":"Mem"}""", problems.single())
    }

    @Test
    fun `a spec without a type is rejected with the spec, also inside another spec`() {
        val packed = """{ "type": "filter", "filters": [{ "allocationRatio": 1.5 }] }"""
        val problems = problemsOf(fileWith(""""allocationPolicies": [{ "name": "packed", "spec": $packed }]"""))

        assertEquals("""a spec has an unknown or missing "type": {"allocationRatio":1.5}""", problems.single())
    }

    @Test
    fun `a file without heaps is rejected`() {
        val problems = problemsOf("""{ "workloads": [{ "name": "t", "path": "p" }], "hosts": [8] }""")

        assertTrue("maxHeapMb" in problems.single(), problems.toString())
    }

    @Test
    fun `a time in a unit OpenDC does not know is rejected, not thrown`() {
        val problems = problemsOf(fileWith(""""checkpointModels": [{ "name": "rare", "spec": { "interval": "1 fortnight" } }]"""))

        assertTrue("1 fortnight" in problems.single(), problems.toString())
    }

    @Test
    fun `text that is not JSON is rejected`() {
        val problems = problemsOf("not a grid")

        assertEquals(1, problems.size)
        assertTrue("\n" !in problems.single(), "the message is one line")
    }

    @Test
    fun `a file that cannot be read is rejected`() {
        val reading = readGrid(dir.resolve("absent.json"))

        assertTrue(reading is GridReading.Rejected, "$reading")
    }

    @Test
    fun `a file whose values do not make a grid is rejected with its problems`() {
        val problems = problemsOf(fileWith(""""tables": [], "repeats": 0"""))

        assertEquals(2, problems.size, problems.toString())
    }

    @Test
    fun `a sound grid has no problems`() {
        assertEquals(emptyList<String>(), valid.problems())
    }

    @Test
    fun `no axis may be empty`() {
        val emptied =
            mapOf(
                "workloads" to valid.copy(workloads = emptyList()),
                "allocationPolicies" to valid.copy(allocationPolicies = emptyList()),
                "failureModels" to valid.copy(failureModels = emptyList()),
                "checkpointModels" to valid.copy(checkpointModels = emptyList()),
                "exportIntervalMinutes" to valid.copy(exportIntervalMinutes = emptyList()),
                "tables" to valid.copy(tables = emptyList()),
                "sampleFractions" to valid.copy(sampleFractions = emptyList()),
                "seeds" to valid.copy(seeds = emptyList()),
                "collectors" to valid.copy(collectors = emptyList()),
                "maxHeapMb" to valid.copy(maxHeapMb = emptyList()),
            )

        for ((key, grid) in emptied) {
            assertEquals(listOf("$key: must not be empty"), grid.problems())
        }
    }

    @Test
    fun `a synthetic workload reads its properties from the file`() {
        val grid =
            gridOf(
                """
                { "workloads": [{ "name": "plane", "synthetic": { "tasks": [10, 100], "fragmentsPerTask": [5], "gpu": [false, true] } }],
                  "hosts": [8], "maxHeapMb": [1024] }
                """,
            )

        val sweep = SyntheticSweep(tasks = listOf(10, 100), fragmentsPerTask = listOf(5), gpu = listOf(false, true))
        assertEquals(sweep, grid.workloads.single().synthetic)
        assertEquals(4, grid.points().size)
    }

    @Test
    fun `a workload is a trace at a path or synthetic properties, never both or neither`() {
        val sweep = SyntheticSweep(tasks = listOf(10), fragmentsPerTask = listOf(1))

        assertProblem(valid.copy(workloads = listOf(GridWorkload("t"))), "workloads 't'", "path", "synthetic")
        assertProblem(valid.copy(workloads = listOf(GridWorkload("t", "p", synthetic = sweep))), "workloads 't'", "path", "synthetic")
    }

    @Test
    fun `a synthetic workload lists its loaders among its properties`() {
        val sweep = SyntheticSweep(tasks = listOf(10), fragmentsPerTask = listOf(1))

        val loaderOutside = GridWorkload("t", efficient = true, synthetic = sweep)

        assertProblem(valid.copy(workloads = listOf(loaderOutside)), "workloads 't' efficient", "synthetic")
    }

    @Test
    fun `the problems of synthetic properties are reported under their workload`() {
        val sweep = SyntheticSweep(tasks = listOf(0), fragmentsPerTask = listOf(1))

        assertProblem(valid.copy(workloads = listOf(GridWorkload("t", synthetic = sweep))), "workloads 't' synthetic.tasks", "0")
    }

    @Test
    fun `two entries may not make traces of the same name`() {
        val stored = GridWorkload("a-t10-f10", "traces/a")
        val synthetic = GridWorkload("a", synthetic = SyntheticSweep(tasks = listOf(10), fragments = listOf(10)))

        assertProblem(valid.copy(workloads = listOf(stored, synthetic)), "a-t10-f10", "more than one")
    }

    @Test
    fun `the synthetic example grid reads`() {
        val grid =
            when (val reading = readGrid(Path.of("src/main/resources/grids/synthetic.json"))) {
                is GridReading.Read -> reading.grid
                is GridReading.Rejected -> fail("rejected: ${reading.problems}")
            }

        assertTrue(grid.workloads.all { it.synthetic != null })
        assertEquals(grid.pointCount(), grid.points().size.toLong())
    }

    @Test
    fun `a workload without hosts of its own needs the grid's`() {
        assertProblem(valid.copy(hosts = emptyList()), "workloads 'surf'", "neither its own nor the grid's")
        assertEquals(1, valid.copy(hosts = emptyList()).problems().size, "borg has its own")
    }

    @Test
    fun `a workload's own hosts may not be an empty list, and the grid's do not stand in for it`() {
        val grid = valid.copy(workloads = listOf(GridWorkload("surf", "traces/surf", hosts = emptyList())))

        assertEquals(listOf("workloads 'surf' hosts: must not be empty"), grid.problems())
    }

    @Test
    fun `a grid whose workloads all bring their hosts needs none of its own`() {
        val grid = valid.copy(workloads = valid.workloads.map { it.copy(hosts = listOf(4)) }, hosts = emptyList())

        assertEquals(emptyList<String>(), grid.problems())
    }

    @Test
    fun `no host count is too small for a workload`() {
        val starved = valid.copy(workloads = valid.workloads.map { it.copy(hosts = listOf(1)) }, hosts = listOf(1))

        assertEquals(emptyList<String>(), starved.problems())
    }

    @Test
    fun `a name holds only what is safe in a file name and a csv cell`() {
        for (name in listOf("two words", "a,b", "a/b", "")) {
            assertProblem(valid.copy(workloads = listOf(GridWorkload(name, "traces/surf"))), "workloads '$name'")
            assertProblem(valid.copy(allocationPolicies = listOf(GridPolicy(name, coreMem))), "allocationPolicies '$name'")
            assertProblem(valid.copy(failureModels = listOf(GridFailure(name, g5k))), "failureModels '$name'")
            assertProblem(valid.copy(checkpointModels = listOf(GridCheckpoint(name))), "checkpointModels '$name'")
        }
    }

    @Test
    fun `a name is used once on its axis`() {
        val twice = valid.workloads + GridWorkload("surf", "traces/other")

        assertProblem(valid.copy(workloads = twice), "workloads 'surf'")
        assertProblem(valid.copy(allocationPolicies = valid.allocationPolicies + GridPolicy("mem", coreMem)), "allocationPolicies 'mem'")
        assertProblem(valid.copy(failureModels = valid.failureModels + GridFailure("g5k", weibull)), "failureModels 'g5k'")
        assertProblem(valid.copy(checkpointModels = valid.checkpointModels + GridCheckpoint("hourly")), "checkpointModels 'hourly'")
    }

    @Test
    fun `two axes may use the same name`() {
        val grid = valid.copy(failureModels = listOf(GridFailure("none", NoFailureSpec)), checkpointModels = listOf(GridCheckpoint("none")))

        assertEquals(emptyList<String>(), grid.problems())
    }

    @Test
    fun `a value is listed once on its axis`() {
        val twiceOnBorg = valid.workloads.map { if (it.name == "borg") it.copy(hosts = listOf(4, 4)) else it }

        assertProblem(valid.copy(hosts = listOf(8, 16, 8)), "hosts", "8")
        assertProblem(valid.copy(workloads = twiceOnBorg), "workloads 'borg'", "hosts", "4")
        assertProblem(valid.copy(exportIntervalMinutes = listOf(5, 5)), "exportIntervalMinutes", "5")
        assertProblem(valid.copy(tables = listOf(TableSet.NONE, TableSet.NONE)), "tables", "NONE")
        assertProblem(valid.copy(sampleFractions = listOf(0.5, 0.5)), "sampleFractions", "0.5")
        assertProblem(valid.copy(seeds = listOf(3, 3)), "seeds", "3")
        assertProblem(valid.copy(collectors = listOf(Collector.G1, Collector.G1)), "collectors", "G1")
        assertProblem(valid.copy(maxHeapMb = listOf(512, 512)), "maxHeapMb", "512")
    }

    @Test
    fun `a spec has one name on its axis`() {
        val policies = valid.allocationPolicies + GridPolicy("default", PrefabAllocationPolicySpec())
        val failures = valid.failureModels + GridFailure("grid5000", g5k)
        val checkpoints = valid.checkpointModels + GridCheckpoint("off")

        assertProblem(valid.copy(allocationPolicies = policies), "allocationPolicies", "'mem'", "'default'")
        assertProblem(valid.copy(failureModels = failures), "failureModels", "'g5k'", "'grid5000'")
        assertProblem(valid.copy(checkpointModels = checkpoints), "checkpointModels", "'nockpt'", "'off'")
    }

    @Test
    fun `host counts, export intervals and heaps are greater than zero`() {
        val negativeOnBorg = valid.workloads.map { if (it.name == "borg") it.copy(hosts = listOf(-4)) else it }

        assertProblem(valid.copy(hosts = listOf(0)), "hosts", "0")
        assertProblem(valid.copy(workloads = negativeOnBorg), "workloads 'borg'", "hosts", "-4")
        assertProblem(valid.copy(exportIntervalMinutes = listOf(0)), "exportIntervalMinutes", "0")
        assertProblem(valid.copy(maxHeapMb = listOf(-1)), "maxHeapMb", "-1")
    }

    @Test
    fun `a seed is zero or more`() {
        assertProblem(valid.copy(seeds = listOf(0, -1)), "seeds", "-1")
        assertEquals(emptyList<String>(), valid.copy(seeds = listOf(0, 1, 42)).problems())
    }

    @Test
    fun `seeds read from the file`() {
        assertEquals(listOf(0, 1, 2), gridOf(fileWith(""""seeds": [0, 1, 2]""")).seeds)
    }

    @Test
    fun `a sample fraction is above zero and at most one`() {
        assertProblem(valid.copy(sampleFractions = listOf(0.0)), "sampleFractions", "0.0")
        assertProblem(valid.copy(sampleFractions = listOf(1.5)), "sampleFractions", "1.5")
        assertEquals(emptyList<String>(), valid.copy(sampleFractions = listOf(1.0, 0.01)).problems())
    }

    @Test
    fun `the timeout and the repeats are at least one`() {
        assertProblem(valid.copy(pointTimeoutMinutes = 0), "pointTimeoutMinutes", "0")
        assertProblem(valid.copy(repeats = 0), "repeats", "0")
    }

    @Test
    fun `what a spec's own validation finds is reported under its key and name`() {
        val overcommitted = GridPolicy("overcommitted", FilterAllocationPolicySpec(filters = listOf(RamFilterSpec(allocationRatio = 0.0))))
        val late = GridFailure("late", TraceBasedFailureSpec(UriReference("failures/late.parquet"), startPoint = 1.5))
        val shrinking = GridCheckpoint("shrinking", CheckpointModelSpec(intervalScaling = 0.0))

        assertProblem(
            valid.copy(allocationPolicies = listOf(overcommitted)),
            "allocationPolicies 'overcommitted'",
            "filters[0].allocationRatio",
        )
        assertProblem(valid.copy(failureModels = listOf(late)), "failureModels 'late'", "startPoint")
        assertProblem(valid.copy(checkpointModels = listOf(shrinking)), "checkpointModels 'shrinking'", "intervalScaling")
    }

    @Test
    fun `more points than the limit are refused before they are built`() {
        val thousand = (1..1000).toList()
        val huge = valid.copy(hosts = thousand, exportIntervalMinutes = thousand, maxHeapMb = thousand)

        assertEquals(1, huge.problems().size, "a product this size would not fit the heap of the test")
        assertProblem(huge, huge.pointCount().toString(), MAX_POINTS.toString())
    }

    @Test
    fun `as many points as the limit are a grid`() {
        val atTheLimit =
            Grid(workloads = listOf(GridWorkload("surf", "traces/surf")), hosts = (1..1000).toList(), maxHeapMb = (1..100).toList())

        assertEquals(MAX_POINTS.toLong(), atTheLimit.pointCount())
        assertEquals(emptyList<String>(), atTheLimit.problems())
    }

    @Test
    fun `every problem is reported at once`() {
        val grid = valid.copy(hosts = listOf(100, 100), tables = emptyList(), maxHeapMb = listOf(0), repeats = 0)

        val problems = grid.problems()

        assertEquals(4, problems.size, problems.toString())
        for (key in listOf("hosts", "tables", "maxHeapMb", "repeats")) {
            assertEquals(1, problems.count { it.startsWith(key) }, "$key in $problems")
        }
    }

    @Test
    fun `a repeat is one problem, and is not reported again as points that share a name`() {
        assertEquals(1, valid.copy(hosts = listOf(100, 100)).problems().size)
        assertEquals(1, valid.copy(failureModels = valid.failureModels + GridFailure("g5k", weibull)).problems().size)
    }

    @Test
    fun `names that run together into one point name are a problem`() {
        val grid =
            valid.copy(
                allocationPolicies = listOf(GridPolicy("a", PrefabAllocationPolicySpec()), GridPolicy("a-b", coreMem)),
                failureModels = listOf(GridFailure("b-c", NoFailureSpec), GridFailure("c", g5k)),
            )

        val problems = grid.problems()

        assertEquals(1, problems.size, problems.toString())
        assertTrue("surf-h100-a-b-c-nockpt-i5m-all-s1.0-seed0-default-x4096m" in problems.single(), problems.toString())
    }

    @Test
    fun `names that run together are reported in the same pass as a repeat they have nothing to do with`() {
        val grid =
            valid.copy(
                workloads = valid.workloads + GridWorkload("surf", "traces/other"),
                hosts = listOf(100, 100),
                allocationPolicies = listOf(GridPolicy("a", PrefabAllocationPolicySpec()), GridPolicy("a-b", coreMem)),
                failureModels = listOf(GridFailure("b-c", NoFailureSpec), GridFailure("c", g5k)),
            )

        val problems = grid.problems()

        assertEquals(3, problems.size, problems.toString())
        for (start in listOf("workloads 'surf': the name", "hosts: 100", "points: ")) {
            assertEquals(1, problems.count { it.startsWith(start) }, "$start in $problems")
        }
    }

    @Test
    fun `the shipped grid reads as 48 points over traces the repository carries`() {
        val grid =
            when (val reading = readGrid(Path.of("src/main/resources/grids/public.json"))) {
                is GridReading.Read -> reading.grid
                is GridReading.Rejected -> fail("rejected: ${reading.problems}")
            }

        assertEquals(48, grid.points().size)
        assertEquals(listOf(4096, 1024, 256), grid.maxHeapMb)
        for (workload in grid.workloads) {
            val reading = inspectTrace(Path.of(workload.path!!))
            assertTrue(reading is TraceReading.Readable, "${workload.name}: $reading")
        }
    }
}
