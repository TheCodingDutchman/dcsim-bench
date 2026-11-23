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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.opendc.bench.Fixtures
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.dsl.hours
import org.opendc.sdk.model.dsl.minutes
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.resource.UriReference
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.scheduler.SchedulerPrefabSpec
import org.opendc.sdk.model.telemetry.OutputFileSpec
import org.opendc.sdk.model.workload.EfficientTraceWorkloadSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import org.opendc.sdk.runner.OpenDC
import org.opendc.sdk.runner.provision.FileSystemResourceProvisioner
import org.opendc.sdk.runner.telemetry.sink.InMemorySink

/** A point is only measured correctly if the scenario its run simulates is the point, setting for setting. */
class ScenariosTest {
    private val workload = PointWorkload(name = "surf", path = "traces/surf", efficient = false)

    private val coreMem = GridPolicy("core-mem", PrefabAllocationPolicySpec(SchedulerPrefabSpec.CoreMem))
    private val g5k = GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp))
    private val hourly = GridCheckpoint("hourly", CheckpointModelSpec(interval = 1.hours, duration = 5.minutes))

    private val point =
        GridPoint(
            workload = workload,
            hosts = 100,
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
    fun `hosts and export settings follow the point`() {
        val scenario = point.copy(hosts = 42, exportIntervalMinutes = 30, tables = TableSet.HOST_ONLY, sampleFraction = 0.5).scenario()

        val hosts =
            scenario.topology.datacenters.orEmpty().sumOf { dc ->
                dc.clusters.sumOf { cluster -> cluster.count * cluster.hosts.sumOf { it.count } }
            }
        assertEquals(42, hosts)
        assertEquals(30 * 60_000L, scenario.exportModel.exportInterval.toMsLong())
        assertEquals(listOf(OutputFileSpec.HOST), scenario.exportModel.filesToExport)
        val workload = scenario.workload as TraceWorkloadSpec
        assertEquals(0.5, workload.sampleFraction)
    }

    @Test
    fun `the trace path is the source, simulated once as scenario zero`() {
        val scenario = point.scenario()

        assertEquals(UriReference("traces/surf"), (scenario.workload as TraceWorkloadSpec).source)
        assertEquals(0, scenario.id)
    }

    @Test
    fun `the scenario runs from the point's seed`() {
        assertEquals(0L, point.scenario().seed)
        assertEquals(42L, point.copy(seed = 42).scenario().seed)
    }

    @Test
    fun `an efficient trace uses the efficient loader`() {
        val workload = point.copy(workload = workload.copy(efficient = true)).scenario().workload

        assertEquals(UriReference("traces/surf"), (workload as EfficientTraceWorkloadSpec).source)
    }

    @Test
    fun `the policy, the failure model and the checkpoint model are the specs of the point's entries`() {
        val scenario = point.copy(allocationPolicy = coreMem, failureModel = g5k, checkpointModel = hourly).scenario()

        assertEquals(coreMem.spec, scenario.allocationPolicy)
        assertEquals(g5k.spec, scenario.failureModel)
        assertEquals(hourly.spec, scenario.checkpointModel)
    }

    @Test
    fun `a checkpoint entry without a spec is a scenario without checkpointing`() {
        assertNull(point.scenario().checkpointModel)
    }

    @Test
    fun `the collector and the heap belong to the JVM and leave the scenario as it is`() {
        val elsewhere = point.copy(collector = Collector.SERIAL, maxHeapMb = 64, reference = false)

        assertEquals(point.scenario(), elsewhere.scenario())
    }

    @Test
    fun `the scenario validates, with and without a failure model and a checkpoint model`() {
        val loaded = point.copy(allocationPolicy = coreMem, failureModel = g5k, checkpointModel = hourly)

        assertEquals(emptyList<Any>(), point.scenario().validate())
        assertEquals(emptyList<Any>(), loaded.scenario().validate())
    }

    @Test
    fun `the bundled traces run their tasks on the hosts of a grid, with either loader`() {
        // OpenDC reads a trace's memory in MiB. A trace in KB asks for a thousand times its memory, and OpenDC drops
        // every task that fits no host. Here task 740 of bitbrains-small asks for 32 cores, and three solvinity tasks
        // for more than 128 GiB.
        assertEquals(1, tasksDropped(PointWorkload(name = "bitbrains-small", path = "bitbrains-small", efficient = false)))
        assertEquals(3, tasksDropped(PointWorkload(name = "solvinity", path = "solvinity_small_efficient", efficient = true)))
    }

    /** The tasks OpenDC terminated on 64 hosts, which without failures are the tasks that fit no host. */
    private fun tasksDropped(workload: PointWorkload): Int {
        val openDc =
            OpenDC
                .builder()
                .provisioner(FileSystemResourceProvisioner(Fixtures.TRACES))
                .sink(InMemorySink(setOf(OutputFileSpec.SERVICE)))
                .parallelism(1)
                .build()

        val run = openDc.simulate(point.copy(workload = workload, hosts = 64).scenario()).runs.single()
        val end = run.metrics!!.service.last()

        assertEquals(end.tasksTotal, end.tasksCompleted + end.tasksTerminated, "every task of ${workload.name} ran to its end")
        return end.tasksTerminated
    }
}
