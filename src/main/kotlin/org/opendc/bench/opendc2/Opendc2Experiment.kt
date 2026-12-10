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

package org.opendc.bench.opendc2

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.opendc.bench.grid.Grid
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.failure.CustomFailureSpec
import org.opendc.sdk.model.failure.FailureModelSpec
import org.opendc.sdk.model.failure.InlineTraceBasedFailureSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.failure.TraceBasedFailureSpec
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.scheduler.AllocationPolicySpec
import org.opendc.sdk.model.scheduler.FilterAllocationPolicySpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.telemetry.ExportColumnsSpec
import org.opendc.sdk.model.telemetry.ExportSpec
import org.opendc.sdk.model.telemetry.OutputFileSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import java.nio.file.Path

/** The output tables of OpenDC 2, under its names for them. It has no table for clusters and none for datacenters. */
private val OPENDC2_TABLES =
    mapOf(
        OutputFileSpec.BATTERY to "battery",
        OutputFileSpec.HOST to "host",
        OutputFileSpec.POWER_SOURCE to "powerSource",
        OutputFileSpec.SERVICE to "service",
        OutputFileSpec.TASK to "task",
    )

/**
 * The experiment file that makes OpenDC 2 simulate this scenario.
 * OpenDC 2 simulates every combination of the lists in an experiment, so each list holds one entry.
 *
 * @param topologyFile Where the topology of the scenario is written, as [toOpendc2Topology] gives it.
 * @param trace Where the trace of the scenario is written, as [writeOpendc2Trace] writes it.
 * @throws IllegalArgumentException for a scenario that cannot be passed on to OpenDC 2.
 */
fun ScenarioSpec.toOpendc2Experiment(
    topologyFile: Path,
    trace: Path,
    outputFolder: Path,
): JsonObject =
    buildJsonObject {
        put("name", name)
        put("outputFolder", outputFolder.toString())
        putJsonArray("topologies") { addJsonObject { put("pathToFile", topologyFile.toString()) } }
        putJsonArray("workloads") { add(workload.asOpendc2Trace().toOpendc2(trace)) }
        putJsonArray("allocationPolicies") { add(allocationPolicy.toOpendc2()) }
        putJsonArray("failureModels") { add(failureModel.toOpendc2()) }
        putJsonArray("maxNumFailures") { add(maxNumFailures) }
        checkpointModel?.let { model -> putJsonArray("checkpointModels") { add(model.toOpendc2()) } }
        putJsonArray("exportModels") { add(exportModel.toOpendc2()) }
        put("initialSeed", seed)
    }

/** The entries of [grid] that cannot be passed on to OpenDC 2, each under its key in the grid file. */
fun opendc2Problems(grid: Grid): List<String> =
    grid.allocationPolicies.mapNotNull { problemOf("allocationPolicies", it.name) { it.spec.toOpendc2() } } +
        grid.failureModels.mapNotNull { problemOf("failureModels", it.name) { it.spec.toOpendc2() } }

/** @throws IllegalArgumentException naming every entry of [grid], read from [file], that cannot be passed on to OpenDC 2. */
fun requireRunsOnOpendc2(
    grid: Grid,
    file: Path,
) {
    val problems = opendc2Problems(grid)
    require(problems.isEmpty()) { "$file is not a grid that can be measured on OpenDC 2:\n" + problems.joinToString("\n") { "  $it" } }
}

private fun problemOf(
    key: String,
    name: String,
    convert: () -> JsonObject,
): String? =
    try {
        convert()
        null
    } catch (e: IllegalArgumentException) {
        "$key '$name': ${e.message}"
    }

private fun TraceWorkloadSpec.toOpendc2(trace: Path): JsonObject =
    buildJsonObject {
        put("pathToFile", trace.toString())
        put("type", "ComputeWorkload")
        put("sampleFraction", sampleFraction)
        put("submissionTime", submissionTime)
        put("deferAll", deferAll)
        put("scalingPolicy", scalingPolicy.name)
    }

private fun AllocationPolicySpec.toOpendc2(): JsonObject =
    when (this) {
        is PrefabAllocationPolicySpec ->
            buildJsonObject {
                put("type", "prefab")
                put("policyName", prefabName.name)
            }
        is FilterAllocationPolicySpec -> throw IllegalArgumentException("only a prefab scheduler is passed on to OpenDC 2")
    }

private fun FailureModelSpec.toOpendc2(): JsonObject =
    when (this) {
        NoFailureSpec -> buildJsonObject { put("type", "no") }
        is PrefabFailureSpec ->
            buildJsonObject {
                put("type", "prefab")
                put("prefabName", prefabName.name)
            }
        is TraceBasedFailureSpec, is InlineTraceBasedFailureSpec, is CustomFailureSpec ->
            throw IllegalArgumentException("only a prefab failure model, or none, is passed on to OpenDC 2")
    }

private fun CheckpointModelSpec.toOpendc2(): JsonObject =
    buildJsonObject {
        put("checkpointInterval", interval.toMsLong())
        put("checkpointDuration", duration.toMsLong())
        put("checkpointIntervalScaling", intervalScaling)
    }

/** Without a selection of columns, a table gets all its columns in OpenDC 2 as in the SDK. */
private fun ExportSpec.toOpendc2(): JsonObject {
    require(columns == ExportColumnsSpec()) { "a selection of columns is not passed on to OpenDC 2" }

    return buildJsonObject {
        put("exportInterval", exportInterval.toSec().toLong())
        put("printFrequency", printFrequency)
        putJsonArray("filesToExport") { filesToExport.mapNotNull { OPENDC2_TABLES[it] }.forEach { add(it) } }
    }
}
