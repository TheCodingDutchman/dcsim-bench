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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.opendc.bench.grid.Collector
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridCheckpoint
import org.opendc.bench.grid.GridFailure
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.GridPolicy
import org.opendc.bench.grid.GridWorkload
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.TableSet
import org.opendc.bench.grid.scenario
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.dsl.hours
import org.opendc.sdk.model.dsl.minutes
import org.opendc.sdk.model.failure.ConstantDistributionSpec
import org.opendc.sdk.model.failure.CustomFailureSpec
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.scheduler.FilterAllocationPolicySpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.scheduler.SchedulerPrefabSpec
import org.opendc.sdk.model.telemetry.ExportColumnsSpec
import org.opendc.sdk.model.telemetry.OnlyColumns
import org.opendc.sdk.model.workload.InlineWorkloadSpec
import java.nio.file.Path

/** The expected files are what OpenDC 2 ran in the measurements this converter was checked against. */
class Opendc2ExperimentTest {
    private val topologyFile = Path.of("/work/topology.json")
    private val trace = Path.of("/work/trace")
    private val outputFolder = Path.of("/work/output")

    private val point =
        GridPoint(
            workload = PointWorkload(name = "bb", path = "bitbrains-small", efficient = false),
            hosts = 16,
            allocationPolicy = GridPolicy("mem", PrefabAllocationPolicySpec()),
            failureModel = GridFailure("nofail", NoFailureSpec),
            checkpointModel = GridCheckpoint("nockpt"),
            exportIntervalMinutes = 5,
            tables = TableSet.ALL,
            sampleFraction = 1.0,
            seed = 0,
            collector = Collector.DEFAULT,
            maxHeapMb = 1024,
            reference = true,
        )

    @Test
    fun `the scenario of a point becomes an experiment that holds one scenario`() {
        val expected =
            """
            {
              "name": "0",
              "outputFolder": "/work/output",
              "topologies": [{ "pathToFile": "/work/topology.json" }],
              "workloads": [
                {
                  "pathToFile": "/work/trace",
                  "type": "ComputeWorkload",
                  "sampleFraction": 1.0,
                  "submissionTime": null,
                  "deferAll": false,
                  "scalingPolicy": "NoDelay"
                }
              ],
              "allocationPolicies": [{ "type": "prefab", "policyName": "Mem" }],
              "failureModels": [{ "type": "no" }],
              "maxNumFailures": [10],
              "exportModels": [
                {
                  "exportInterval": 300,
                  "printFrequency": null,
                  "filesToExport": ["battery", "host", "powerSource", "service", "task"]
                }
              ],
              "initialSeed": 0
            }
            """

        assertEquals(json(expected), experimentOf(point.scenario()))
    }

    @Test
    fun `a scheduler, a failure model, a checkpoint model and a seed reach OpenDC 2 under its own keys`() {
        val loaded =
            point.copy(
                allocationPolicy = GridPolicy("core-mem", PrefabAllocationPolicySpec(SchedulerPrefabSpec.CoreMem)),
                failureModel = GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp)),
                checkpointModel = GridCheckpoint("hourly", CheckpointModelSpec(interval = 1.hours, duration = 5.minutes)),
                seed = 3,
            )

        val experiment = experimentOf(loaded.scenario())

        assertEquals(json("""[{ "type": "prefab", "policyName": "CoreMem" }]"""), experiment["allocationPolicies"])
        assertEquals(json("""[{ "type": "prefab", "prefabName": "G5k06Exp" }]"""), experiment["failureModels"])
        assertEquals(
            json("""[{ "checkpointInterval": 3600000, "checkpointDuration": 300000, "checkpointIntervalScaling": 1.0 }]"""),
            experiment["checkpointModels"],
        )
        assertEquals(json("3"), experiment["initialSeed"])
    }

    @Test
    fun `the tables that OpenDC 2 does not have are left out`() {
        assertEquals(json("""["battery", "host", "powerSource", "service", "task"]"""), filesToExport(point.copy(tables = TableSet.ALL)))
        assertEquals(json("""["host"]"""), filesToExport(point.copy(tables = TableSet.HOST_ONLY)))
        assertEquals(json("""["service"]"""), filesToExport(point.copy(tables = TableSet.SERVICE_ONLY)))
        assertEquals(json("[]"), filesToExport(point.copy(tables = TableSet.NONE)))
    }

    @Test
    fun `a selection of columns, which a grid point cannot hold, is not passed on`() {
        val scenario = point.scenario()
        val chosen = ExportColumnsSpec(host = OnlyColumns(setOf("timestamp", "cpu_usage")))

        assertThrows(IllegalArgumentException::class.java) {
            experimentOf(scenario.copy(exportModel = scenario.exportModel.copy(columns = chosen)))
        }
    }

    @Test
    fun `a trace for the efficient loader is passed on as a trace, since OpenDC 2 has one loader`() {
        val efficient = point.copy(workload = point.workload.copy(efficient = true))

        assertEquals(experimentOf(point.scenario())["workloads"], experimentOf(efficient.scenario())["workloads"])
    }

    @Test
    fun `a workload that is not a trace cannot be passed on`() {
        val inline = point.scenario().copy(workload = InlineWorkloadSpec(emptyList()))

        assertThrows(IllegalArgumentException::class.java) { experimentOf(inline) }
    }

    @Test
    fun `the entries of a grid that cannot be passed on are named under their keys`() {
        val anySampler = ConstantDistributionSpec(1.0)
        val grid =
            Grid(
                workloads = listOf(GridWorkload(name = "bb", path = "bitbrains-small")),
                hosts = listOf(16),
                allocationPolicies =
                    listOf(
                        GridPolicy("mem", PrefabAllocationPolicySpec()),
                        GridPolicy("filters", FilterAllocationPolicySpec()),
                    ),
                failureModels =
                    listOf(
                        GridFailure("nofail", NoFailureSpec),
                        GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp)),
                        GridFailure("own", CustomFailureSpec(anySampler, anySampler, anySampler)),
                    ),
                maxHeapMb = listOf(1024),
            )

        assertEquals(
            listOf(
                "allocationPolicies 'filters': only a prefab scheduler is passed on to OpenDC 2",
                "failureModels 'own': only a prefab failure model, or none, is passed on to OpenDC 2",
            ),
            opendc2Problems(grid),
        )
    }

    private fun experimentOf(scenario: ScenarioSpec): JsonObject = scenario.toOpendc2Experiment(topologyFile, trace, outputFolder)

    private fun filesToExport(point: GridPoint) =
        experimentOf(point.scenario()).getValue("exportModels").jsonArray.single().jsonObject["filesToExport"]

    private fun json(text: String) = Json.parseToJsonElement(text)
}
