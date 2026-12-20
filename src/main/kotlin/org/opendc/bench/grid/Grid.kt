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

import kotlinx.serialization.Serializable
import org.opendc.bench.synthetic.SyntheticSweep
import org.opendc.bench.synthetic.SyntheticTrace
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.failure.FailureModelSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.scheduler.AllocationPolicySpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.telemetry.OutputFileSpec

/**
 * What to measure: eleven axes, each a list of values, and one point for every combination.
 * The first value of every axis but the heap marks the reference slice, see [GridPoint.reference].
 *
 * No host count is too small for a workload: too few hosts simulate an under-provisioned data center.
 *
 * @property seeds Only the failure model draws from the seed.
 * @property maxHeapMb The `-Xmx` of a run, in MiB.
 */
@Serializable
data class Grid(
    val workloads: List<GridWorkload>,
    val hosts: List<Int> = emptyList(),
    val allocationPolicies: List<GridPolicy> = listOf(GridPolicy("mem", PrefabAllocationPolicySpec())),
    val failureModels: List<GridFailure> = listOf(GridFailure("nofail", NoFailureSpec)),
    val checkpointModels: List<GridCheckpoint> = listOf(GridCheckpoint("nockpt")),
    val exportIntervalMinutes: List<Int> = listOf(5),
    val tables: List<TableSet> = listOf(TableSet.ALL),
    val sampleFractions: List<Double> = listOf(1.0),
    val seeds: List<Int> = listOf(0),
    val collectors: List<Collector> = listOf(Collector.DEFAULT),
    val maxHeapMb: List<Int>,
    val pointTimeoutMinutes: Int = 30,
    val repeats: Int = 1,
) {
    /** The trace varies slowest and the heap fastest. */
    fun points(): List<GridPoint> {
        val combinations = axisSizes().values.fold(1) { count, size -> count * size }

        return workloads.flatMap { workload ->
            val hosts = hostsOf(workload)

            workload.traces().flatMap { trace ->
                hosts.flatMap { count ->
                    (0 until combinations).map { combination -> point(trace, count, count == hosts.first(), combination) }
                }
            }
        }
    }

    private fun point(
        workload: PointWorkload,
        hosts: Int,
        firstHosts: Boolean,
        combination: Int,
    ): GridPoint {
        var rem = combination
        val heap = maxHeapMb[rem % maxHeapMb.size].also { rem /= maxHeapMb.size }
        val otherAxesAtFirstValue = rem == 0

        val collector = collectors[rem % collectors.size].also { rem /= collectors.size }
        val seed = seeds[rem % seeds.size].also { rem /= seeds.size }
        val sampleFraction = sampleFractions[rem % sampleFractions.size].also { rem /= sampleFractions.size }
        val tableSet = tables[rem % tables.size].also { rem /= tables.size }
        val interval = exportIntervalMinutes[rem % exportIntervalMinutes.size].also { rem /= exportIntervalMinutes.size }
        val checkpoint = checkpointModels[rem % checkpointModels.size].also { rem /= checkpointModels.size }
        val failure = failureModels[rem % failureModels.size].also { rem /= failureModels.size }
        val policy = allocationPolicies[rem % allocationPolicies.size]

        return GridPoint(
            workload = workload,
            hosts = hosts,
            allocationPolicy = policy,
            failureModel = failure,
            checkpointModel = checkpoint,
            exportIntervalMinutes = interval,
            tables = tableSet,
            sampleFraction = sampleFraction,
            seed = seed,
            collector = collector,
            maxHeapMb = heap,
            reference = otherAxesAtFirstValue && firstHosts,
        )
    }

    fun pointCount(): Long = axisSizes().values.fold(workloadHostPairs()) { count, size -> count * size }

    fun workloadHostPairs(): Long = workloads.sumOf { it.traceCount() * hostsOf(it).size }

    /** The sizes of the nine axes other than the workload and the hosts, slowest first, under their keys in the grid file. */
    fun axisSizes(): Map<String, Int> =
        mapOf(
            "allocationPolicies" to allocationPolicies.size,
            "failureModels" to failureModels.size,
            "checkpointModels" to checkpointModels.size,
            "exportIntervalMinutes" to exportIntervalMinutes.size,
            "tables" to tables.size,
            "sampleFractions" to sampleFractions.size,
            "seeds" to seeds.size,
            "collectors" to collectors.size,
            "maxHeapMb" to maxHeapMb.size,
        )

    /** The product the points come from, such as `3 workload-host pairs x 2 tables x 3 maxHeapMb`, without the axes of one value. */
    fun describeProduct(): String {
        val pairs = workloadHostPairs()
        val others = axisSizes().filterValues { it > 1 }.entries.joinToString("") { (key, size) -> " x $size $key" }

        return "$pairs workload-host ${if (pairs == 1L) "pair" else "pairs"}$others"
    }

    fun pointWorkloads(): List<PointWorkload> = workloads.flatMap { it.traces() }

    fun hostsOf(workload: GridWorkload): List<Int> = workload.hosts ?: hosts
}

/**
 * A stored trace, or the properties of synthetic traces to generate.
 *
 * @property path A directory with `tasks.parquet` and `fragments.parquet`, relative to the traces root.
 *   It is parsed as a URI, so it must not hold spaces, `%` or a drive letter.
 * @property efficient Whether the efficient loader reads the trace. That loader needs a `num_fragments` column.
 */
@Serializable
data class GridWorkload(
    val name: String,
    val path: String? = null,
    val efficient: Boolean = false,
    val hosts: List<Int>? = null,
    val synthetic: SyntheticSweep? = null,
) {
    fun traces(): List<PointWorkload> =
        synthetic?.traces(name)?.map { PointWorkload(name = it.name, path = it.filesName, efficient = it.efficient, synthetic = it) }
            ?: listOf(PointWorkload(name = name, path = path.orEmpty(), efficient = efficient))

    fun traceCount(): Long = synthetic?.count() ?: 1L
}

@Serializable
data class GridPolicy(
    val name: String,
    val spec: AllocationPolicySpec,
)

@Serializable
data class GridFailure(
    val name: String,
    val spec: FailureModelSpec,
)

@Serializable
data class GridCheckpoint(
    val name: String,
    val spec: CheckpointModelSpec? = null,
)

@Serializable
enum class TableSet(val files: List<OutputFileSpec>) {
    ALL(OutputFileSpec.entries),
    HOST_ONLY(listOf(OutputFileSpec.HOST)),
    SERVICE_ONLY(listOf(OutputFileSpec.SERVICE)),
    NONE(emptyList()),
}

@Serializable
enum class Collector(val flag: String) {
    DEFAULT(""),
    SERIAL("-XX:+UseSerialGC"),
    G1("-XX:+UseG1GC"),
    PARALLEL("-XX:+UseParallelGC"),
}

/**
 * @property reference Whether every axis but the workload and the heap is at its first value, and the
 *   host count is the first of its workload. Leaving out the heap means a larger heap added later
 *   leaves no stale flag: the reference point of a workload is its flagged point with the largest heap.
 */
data class GridPoint(
    val workload: PointWorkload,
    val hosts: Int,
    val allocationPolicy: GridPolicy,
    val failureModel: GridFailure,
    val checkpointModel: GridCheckpoint,
    val exportIntervalMinutes: Int,
    val tables: TableSet,
    val sampleFraction: Double,
    val seed: Int,
    val collector: Collector,
    val maxHeapMb: Int,
    val reference: Boolean,
) {
    /**
     * Names the eleven values and nothing else, so a value added to an axis keeps every existing name.
     * It is safe as a file name and a CSV cell, since reading a grid checks its names.
     */
    val id: String
        get() = parts.joinToString("-")

    val parts: List<String>
        get() = scenarioParts + listOf(collector.name.lowercase(), "x${maxHeapMb}m")

    /** [id] without the collector and the heap, which shape only the JVM and not the simulation. */
    val scenarioId: String
        get() = scenarioParts.joinToString("-")

    private val scenarioParts: List<String>
        get() =
            listOf(
                workload.name,
                "h$hosts",
                allocationPolicy.name,
                failureModel.name,
                checkpointModel.name,
                "i${exportIntervalMinutes}m",
                tables.name.lowercase(),
                "s$sampleFraction",
                "seed$seed",
            )
}

/**
 * The trace one point simulates.
 *
 * @property path Relative to the traces root of the run: the stored traces, or where [synthetic] is generated.
 */
data class PointWorkload(
    val name: String,
    val path: String,
    val efficient: Boolean,
    val synthetic: SyntheticTrace? = null,
)
