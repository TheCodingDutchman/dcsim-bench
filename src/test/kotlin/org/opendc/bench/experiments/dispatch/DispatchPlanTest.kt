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

package org.opendc.bench.experiments.dispatch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.opendc.bench.grid.Collector
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridFailure
import org.opendc.bench.grid.GridWorkload
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.TableSet
import org.opendc.bench.grid.scenario
import org.opendc.bench.synthetic.SyntheticSweep
import org.opendc.sdk.model.experiment.ExperimentSpec
import org.opendc.sdk.model.experiment.expand
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.resource.NamedReference
import org.opendc.sdk.model.serialization.SdkJson

class DispatchPlanTest {
    private val stored = GridWorkload(name = "bb", path = "bitbrains-small")

    private val sweep =
        GridWorkload(
            name = "mix",
            synthetic = SyntheticSweep(tasks = listOf(10, 20), fragmentsPerTask = listOf(4), efficient = listOf(false, true)),
            hosts = listOf(4),
        )

    private val grid =
        Grid(
            workloads = listOf(stored, sweep),
            hosts = listOf(8, 16),
            failureModels = listOf(GridFailure("nofail", NoFailureSpec), GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp))),
            tables = listOf(TableSet.ALL, TableSet.NONE),
            seeds = listOf(5, 0, 1, 2),
            collectors = listOf(Collector.DEFAULT, Collector.G1),
            maxHeapMb = listOf(512, 256),
        )

    private val slugOf: (PointWorkload) -> String = { "me/${it.path}" }

    @Test
    fun `each workload entry is an experiment for each block of consecutive seeds`() {
        val names = PlannedExperiment.plan(grid).map { it.name }

        assertEquals(listOf("bb seeds 0-2", "bb seed 5", "mix seeds 0-2", "mix seed 5"), names)
    }

    @Test
    fun `the server chooses the heap and the collector, so each scenario of the grid is one run`() {
        val runs = PlannedExperiment.plan(grid).flatMap { it.points }

        assertEquals(grid.points().map { it.scenarioId }.distinct().sorted(), runs.map { it.scenarioId }.sorted())
    }

    @Test
    fun `an experiment's document expands to the scenarios of its points, its seeds as one block`() {
        val experiment = PlannedExperiment.plan(grid).first { it.name == "mix seeds 0-2" }

        val spec = experiment.spec(slugOf)

        assertEquals(3, spec.runs)
        assertEquals(0L, spec.initialSeed)
        assertEquals(experiment.points.size, spec.expand().size)
        assertEquals(setOf("me/mix-t10-f40", "me/mix-t20-f80"), spec.references().map { (it.reference as NamedReference).name }.toSet())
    }

    @Test
    fun `each run of the document the server stored is traced back to its point`() {
        val experiment = PlannedExperiment.plan(grid).first { it.name == "mix seeds 0-2" }
        val sent = SdkJson.json.encodeToString(ExperimentSpec.serializer(), experiment.spec(slugOf))
        val stored = SdkJson.json.decodeFromString(ExperimentSpec.serializer(), sent)

        val matched = experiment.pointsOf(stored, slugOf)

        assertEquals(experiment.points.toSet(), matched.map { it.second }.toSet())
        for ((scenario, point) in matched) {
            assertEquals(point.scenario(NamedReference(slugOf(point.workload))).copy(id = scenario.id, name = scenario.name), scenario)
        }
    }

    @Test
    fun `a run the server holds that is none of the points is named`() {
        val experiments = PlannedExperiment.plan(grid)
        val other = experiments.first { it.name == "bb seeds 0-2" }.spec(slugOf)

        val failure = assertThrows<IllegalArgumentException> { experiments.first { it.name == "mix seeds 0-2" }.pointsOf(other, slugOf) }

        assertTrue("another grid" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `two traces whose files are the same cannot be told apart, and are named`() {
        val experiment = PlannedExperiment.plan(grid).first { it.name == "mix seeds 0-2" }

        val failure = assertThrows<IllegalArgumentException> { experiment.spec { "me/one" } }

        assertTrue("'mix-t10-f40' and 'mix-t20-f80'" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun `an entry with more runs than a server takes is split between its traces`() {
        val wide =
            grid.copy(
                workloads = listOf(sweep.copy(hosts = (1..3000).toList())),
                failureModels = grid.failureModels.take(1),
                tables = grid.tables.take(1),
                seeds = listOf(0),
            )

        val experiments = PlannedExperiment.plan(wide)

        assertEquals(listOf("mix seed 0 part 1 of 2", "mix seed 0 part 2 of 2"), experiments.map { it.name })
        assertEquals(listOf(3, 1), experiments.map { it.traces.size })
        assertTrue(experiments.all { it.points.size <= SERVER_MAX_RUNS })
    }

    @Test
    fun `a trace that alone makes more runs than a server takes is refused in plain words`() {
        val wide = grid.copy(workloads = listOf(stored), hosts = (1..2501).toList(), seeds = listOf(0))

        val failure = assertThrows<IllegalArgumentException> { PlannedExperiment.plan(wide) }

        assertEquals(
            "workloads 'bb': a trace makes 10004 runs with the seed 0, more than the 10000 a server takes in one experiment",
            failure.message,
        )
    }

    @Test
    fun `each repeat is an experiment of its own`() {
        val names = PlannedExperiment.plan(grid.copy(workloads = listOf(stored), seeds = listOf(0), repeats = 2)).map { it.name }

        assertEquals(listOf("bb seed 0 repeat 1", "bb seed 0 repeat 2"), names)
    }
}
