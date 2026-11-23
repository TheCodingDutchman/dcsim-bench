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
 * What to measure: eleven axes, each a list of values, and one point for every combination of them.
 *
 * A workload runs on its own host counts when it has them, and on [hosts] otherwise. No host count
 * is too small for a workload: too few hosts simulate an under-provisioned data center, and what
 * that costs is worth measuring. A synthetic workload stands for one trace per combination of its
 * properties, and each of these traces is a workload of its own.
 *
 * The first value of an axis is its reference value, see [GridPoint.reference].
 *
 * @property seeds Each value is the seed a run's scenario starts from. Only the failure model draws from it.
 * @property maxHeapMb Each value is the `-Xmx` of a run, in MiB.
 * @property pointTimeoutMinutes How long one run may take before it is killed and recorded as such.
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
    fun hostsOf(workload: GridWorkload): List<Int> = workload.hosts ?: hosts

    /** Every trace the points simulate, in the order of the points. */
    fun pointWorkloads(): List<PointWorkload> = workloads.flatMap { it.traces() }

    /** How many pairs of a trace and one of its host counts there are. Each meets every combination of the other nine axes. */
    fun workloadHostPairs(): Long = workloads.sumOf { it.traceCount() * hostsOf(it).size }

    /** How many values each of the other nine axes has, under its key in the grid file. The slowest axis comes first. */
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

    /** How many points [points] returns, without building them. */
    fun pointCount(): Long = axisSizes().values.fold(workloadHostPairs()) { count, size -> count * size }

    /**
     * Every point: each trace on each of its host counts, with every combination of the other nine
     * axes. The trace varies slowest and the heap fastest. An empty axis leaves no points.
     */
    fun points(): List<GridPoint> {
        val combinations = axisSizes().values.fold(1) { count, size -> count * size }

        return workloads.flatMap { workload ->
            val hosts = hostsOf(workload)

            workload.traces().flatMap { trace ->
                hosts.flatMap { count ->
                    (0 until combinations).map { index -> point(trace, count, count == hosts.first(), index) }
                }
            }
        }
    }

    /** Reads [index] as a number with one digit per axis, the way the SDK expands an experiment into scenarios. */
    private fun point(
        workload: PointWorkload,
        hosts: Int,
        firstHosts: Boolean,
        index: Int,
    ): GridPoint {
        var rem = index
        val heap = maxHeapMb[rem % maxHeapMb.size].also { rem /= maxHeapMb.size }

        // What is left counts through every axis but the heap, so it is zero on their first values
        val reference = rem == 0 && firstHosts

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
            reference = reference,
        )
    }
}

/**
 * An entry of the workloads: a stored trace, or the properties of synthetic traces to generate.
 *
 * @property path A directory holding `tasks.parquet` and `fragments.parquet`, relative to the traces
 *   root. Parsed as a URI, so it must not contain spaces, `%` or a drive letter.
 * @property efficient Whether to load the stored trace through the efficient loader, which needs `num_fragments`.
 * @property hosts The host counts this workload runs on in place of the grid's.
 * @property synthetic In place of a [path], the traces to generate. Their loaders are among these properties.
 */
@Serializable
data class GridWorkload(
    val name: String,
    val path: String? = null,
    val efficient: Boolean = false,
    val hosts: List<Int>? = null,
    val synthetic: SyntheticSweep? = null,
) {
    /** The trace of a stored entry, or one trace for each combination of the synthetic properties. */
    fun traces(): List<PointWorkload> =
        synthetic?.traces(name)?.map { PointWorkload(name = it.name, path = it.filesName, efficient = it.efficient, synthetic = it) }
            ?: listOf(PointWorkload(name = name, path = path.orEmpty(), efficient = efficient))

    /** How many traces [traces] returns, without building them. */
    fun traceCount(): Long = synthetic?.count() ?: 1L
}

/**
 * The trace one point simulates. Its [name] stands for the trace in point names and results.
 *
 * @property path Relative to the traces root of the run: the stored traces, or where [synthetic] is generated.
 * @property synthetic The generated trace, or null for a stored one.
 */
data class PointWorkload(
    val name: String,
    val path: String,
    val efficient: Boolean,
    val synthetic: SyntheticTrace? = null,
)

/**
 * An allocation policy under the name that stands for it in point names and rows. The spec is
 * written as an OpenDC experiment file writes it, as is that of a failure or a checkpoint model.
 */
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

/** Without a [spec], the point runs without checkpointing. */
@Serializable
data class GridCheckpoint(
    val name: String,
    val spec: CheckpointModelSpec? = null,
)

/** Which tables a point exports. */
@Serializable
enum class TableSet(val files: List<OutputFileSpec>) {
    ALL(OutputFileSpec.entries),
    HOST_ONLY(listOf(OutputFileSpec.HOST)),
    NONE(emptyList()),
}

/** The garbage collector a point runs under; [DEFAULT] adds no flag and lets the JVM's ergonomics choose. */
@Serializable
enum class Collector(val flag: String) {
    DEFAULT(""),
    SERIAL("-XX:+UseSerialGC"),
    G1("-XX:+UseG1GC"),
    PARALLEL("-XX:+UseParallelGC"),
}

/**
 * One value of every axis; a run measures it once.
 *
 * @property reference Whether every axis but the workload and the heap is at its first value, with
 *   the host count the first of its workload. The heap is left out so that a larger heap added
 *   later leaves no stale flag: the reference point of a workload is its flagged point with the
 *   largest heap.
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
     * Names the eleven values and nothing else, so a value added to an axis keeps every name there
     * was. Safe as a file name and a CSV cell, since a grid that is read has its names checked.
     */
    val id: String
        get() = parts.joinToString("-")

    /** What [id] joins. Points that differ in a name or a value differ in a part, where their ids can come out alike. */
    val parts: List<String>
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
                collector.name.lowercase(),
                "x${maxHeapMb}m",
            )
}
