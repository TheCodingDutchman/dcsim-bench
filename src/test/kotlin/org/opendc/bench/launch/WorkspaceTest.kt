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

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.Fixtures
import org.opendc.bench.grid.Collector
import org.opendc.bench.grid.GridCheckpoint
import org.opendc.bench.grid.GridFailure
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.GridPolicy
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.TableSet
import org.opendc.bench.grid.scenario
import org.opendc.bench.run.RunRequest
import org.opendc.bench.run.Simulator
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.dsl.hours
import org.opendc.sdk.model.dsl.minutes
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.scheduler.SchedulerPrefabSpec
import org.opendc.sdk.model.serialization.SdkJson
import java.nio.file.Files
import java.nio.file.Path

/** The request is all the run knows, and the run starts in its workspace, so nothing in it may be relative. */
class WorkspaceTest {
    @TempDir
    lateinit var dir: Path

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

    private val scenario = point.scenario()

    @Test
    fun `the request carries the scenario and the absolute traces root`() {
        val request = requestOf(prepareWorkspace(scenario, Fixtures.TRACES, dir, Simulator.OPENDC3))

        assertEquals(Fixtures.TRACES.toString(), request.inputs)
        assertEquals(scenario, request.scenario)
    }

    @Test
    fun `a policy, a failure model and a checkpoint model reach the run as the point has them`() {
        val loaded =
            point.copy(
                allocationPolicy = GridPolicy("core-mem", PrefabAllocationPolicySpec(SchedulerPrefabSpec.CoreMem)),
                failureModel = GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp)),
                checkpointModel = GridCheckpoint("hourly", CheckpointModelSpec(interval = 1.hours, duration = 5.minutes)),
            ).scenario()

        val request = requestOf(prepareWorkspace(loaded, Fixtures.TRACES, dir, Simulator.OPENDC3))

        assertEquals(loaded, request.scenario)
    }

    @Test
    fun `relative directories still give absolute paths`() {
        val here = Path.of("").toAbsolutePath()

        val workspace = prepareWorkspace(scenario, here.relativize(Fixtures.TRACES), here.relativize(dir), Simulator.OPENDC3)

        assertEquals(Fixtures.TRACES.toString(), requestOf(workspace).inputs)
        val paths =
            listOf(
                workspace.dir,
                workspace.request,
                workspace.outputDir,
                workspace.simulated,
                workspace.peakMemory,
                workspace.recording,
                workspace.recordingRepository,
                workspace.log,
            )
        assertEquals(emptyList<Path>(), paths.filterNot { it.isAbsolute })
    }

    @Test
    fun `a run on OpenDC 2 gets an experiment that names its topology, its copy of the trace and its output by absolute paths`() {
        val here = Path.of("").toAbsolutePath()

        val workspace = prepareWorkspace(scenario, here.relativize(Fixtures.TRACES), here.relativize(dir), Simulator.OPENDC2)

        val experiment = Json.parseToJsonElement(Files.readString(workspace.request)).jsonObject
        val topology = Path.of(pathToFile(experiment, "topologies"))
        assertEquals(workspace.dir.resolve(OPENDC2_TOPOLOGY_FILE), topology)
        assertTrue(topology.isAbsolute && Files.isRegularFile(topology), "the topology is written beside the experiment")
        val trace = Path.of(pathToFile(experiment, "workloads"))
        assertEquals(workspace.dir.resolve(OPENDC2_TRACE_DIR), trace)
        assertTrue(Files.isRegularFile(trace.resolve("tasks.parquet")) && Files.isRegularFile(trace.resolve("fragments.parquet")))
        assertEquals(workspace.outputDir.toString(), experiment.getValue("outputFolder").jsonPrimitive.content)
    }

    @Test
    fun `a stale workspace is cleared before the request is written`() {
        Files.createDirectories(dir.resolve("output/raw-output/0/seed=0"))
        Files.writeString(dir.resolve("simulated.json"), "left by a killed attempt")
        Files.writeString(dir.resolve("output/raw-output/0/seed=0/host.parquet"), "left by a killed attempt")

        val workspace = prepareWorkspace(scenario, Fixtures.TRACES, dir, Simulator.OPENDC3)

        assertFalse(Files.exists(workspace.simulated), "the old seconds would be read as this run's")
        assertFalse(Files.exists(workspace.outputDir), "the old output would be counted as this run's")
    }

    private fun pathToFile(
        experiment: JsonObject,
        list: String,
    ): String = experiment.getValue(list).jsonArray.single().jsonObject.getValue("pathToFile").jsonPrimitive.content

    private fun requestOf(workspace: Workspace): RunRequest =
        SdkJson.json.decodeFromString(RunRequest.serializer(), Files.readString(workspace.request))
}
