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

import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.scenario
import org.opendc.sdk.model.experiment.ExperimentSpec
import org.opendc.sdk.model.experiment.expand
import org.opendc.sdk.model.resource.NamedReference
import org.opendc.sdk.model.scenario.ScenarioSpec

const val SERVER_MAX_RUNS = 10_000

/**
 * One experiment for a server: traces of one workload entry of a grid, on the entry's host
 * counts, under every combination of the other axes but the collector and the heap, for a block
 * of consecutive seeds.
 *
 * @property points One per run. The server chooses the JVM and the heap of each run itself, so
 *   points that differ only in those are one run, and stand here with the grid's first collector
 *   and first heap.
 */
data class PlannedExperiment(
    val name: String,
    val points: List<GridPoint>,
) {
    val traces: List<PointWorkload>
        get() = points.map { it.workload }.distinct()

    /** The document that runs exactly these points, each trace named by its library slug. */
    fun spec(slugOf: (PointWorkload) -> String): ExperimentSpec {
        val scenarios = runsOf(slugOf).keys
        val seeds = scenarios.map { it.seed }

        val spec =
            ExperimentSpec(
                topologies = scenarios.mapTo(LinkedHashSet()) { it.topology },
                workloads = scenarios.mapTo(LinkedHashSet()) { it.workload },
                allocationPolicies = scenarios.mapTo(LinkedHashSet()) { it.allocationPolicy },
                failureModels = scenarios.mapTo(LinkedHashSet()) { it.failureModel },
                maxNumFailures = scenarios.mapTo(LinkedHashSet()) { it.maxNumFailures },
                checkpointModels = scenarios.mapTo(LinkedHashSet()) { it.checkpointModel },
                exportModels = scenarios.mapTo(LinkedHashSet()) { it.exportModel },
                runs = seeds.distinct().size,
                initialSeed = seeds.min(),
                name = name,
            )

        check(spec.expand().map(::withoutPlace).toSet() == scenarios) { "$name: the points are not every combination of their values" }
        return spec
    }

    /** The point that each run of [stored], the document as the server keeps it, stands for. */
    fun pointsOf(
        stored: ExperimentSpec,
        slugOf: (PointWorkload) -> String,
    ): List<Pair<ScenarioSpec, GridPoint>> {
        val runs = runsOf(slugOf)

        val matched =
            stored.expand().map { scenario ->
                val point =
                    requireNotNull(runs[withoutPlace(scenario)]) {
                        "$name: scenario ${scenario.id} with seed ${scenario.seed} on the server is none of the grid's points. " +
                            "Does the project hold the experiments of another grid?"
                    }
                scenario to point
            }

        require(matched.size == points.size && matched.map { it.second }.toSet().size == points.size) {
            "$name: the server holds ${matched.size} runs for the ${points.size} points"
        }
        return matched
    }

    private fun runsOf(slugOf: (PointWorkload) -> String): Map<ScenarioSpec, GridPoint> {
        val runs = points.groupBy { withoutPlace(it.scenario(NamedReference(slugOf(it.workload)))) }

        val sameFiles = runs.values.filter { it.size > 1 }.map { points -> points.map { it.workload.name }.distinct() }
        require(sameFiles.isEmpty()) {
            "$name: " + sameFiles.joinToString("; ") { traces -> "${traces.joinToString(" and ") { "'$it'" }} have the same files" } +
                ", so the server cannot run them as different traces"
        }

        return runs.mapValues { it.value.single() }
    }

    companion object {
        /**
         * The experiments that run every point of [grid] once, and again for each repeat. Each
         * workload entry makes one experiment for each block of consecutive seeds, split between
         * its traces where it would hold more runs than a server takes.
         */
        fun plan(grid: Grid): List<PlannedExperiment> {
            val runs = grid.points().filter { it.collector == grid.collectors.first() && it.maxHeapMb == grid.maxHeapMb.first() }
            val seedBlocks = consecutive(grid.seeds.sorted())

            val experiments =
                grid.workloads.flatMap { entry ->
                    val traces = entry.traces().map { it.name }.toSet()
                    val ofEntry = runs.filter { it.workload.name in traces }

                    seedBlocks.flatMap { seeds ->
                        val runsByTrace = ofEntry.filter { it.seed in seeds }.groupBy { it.workload }.values
                        val perTrace = runsByTrace.first().size
                        require(perTrace <= SERVER_MAX_RUNS) {
                            "workloads '${entry.name}': a trace makes $perTrace runs with the ${seedsLabel(seeds)}, " +
                                "more than the $SERVER_MAX_RUNS a server takes in one experiment"
                        }

                        val parts = runsByTrace.chunked(SERVER_MAX_RUNS / perTrace).map { it.flatten() }
                        parts.mapIndexed { index, points -> PlannedExperiment(nameOf(entry.name, seeds, index, parts.size), points) }
                    }
                }

            if (grid.repeats == 1) {
                return experiments
            }
            return experiments.flatMap { experiment -> (1..grid.repeats).map { experiment.copy(name = "${experiment.name} repeat $it") } }
        }

        private fun nameOf(
            entry: String,
            seeds: IntRange,
            part: Int,
            parts: Int,
        ): String = if (parts == 1) "$entry ${seedsLabel(seeds)}" else "$entry ${seedsLabel(seeds)} part ${part + 1} of $parts"

        private fun seedsLabel(seeds: IntRange): String =
            if (seeds.first == seeds.last) "seed ${seeds.first}" else "seeds ${seeds.first}-${seeds.last}"

        private fun consecutive(sorted: List<Int>): List<IntRange> =
            sorted.fold(mutableListOf<IntRange>()) { blocks, seed ->
                val last = blocks.lastOrNull()
                if (last != null && seed == last.last + 1) {
                    blocks[blocks.lastIndex] = last.first..seed
                } else {
                    blocks.add(seed..seed)
                }
                blocks
            }

        private fun withoutPlace(scenario: ScenarioSpec): ScenarioSpec = scenario.copy(id = 0, name = "", experimentName = "")
    }
}
