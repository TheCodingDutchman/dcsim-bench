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

import org.opendc.sdk.model.dsl.ghz
import org.opendc.sdk.model.dsl.gib
import org.opendc.sdk.model.dsl.minutes
import org.opendc.sdk.model.resource.UriReference
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.telemetry.ExportSpec
import org.opendc.sdk.model.topology.ClusterSpec
import org.opendc.sdk.model.topology.CpuSpec
import org.opendc.sdk.model.topology.DataCenterSpec
import org.opendc.sdk.model.topology.HostSpec
import org.opendc.sdk.model.topology.MemorySpec
import org.opendc.sdk.model.topology.TopologySpec
import org.opendc.sdk.model.workload.EfficientTraceWorkloadSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import org.opendc.sdk.model.workload.WorkloadSpec

/** The cores of every simulated host. */
const val HOST_CORES = 16

/** The speed of every core of a simulated host. */
const val HOST_CORE_GHZ = 2

private const val HOST_MEMORY_GIB = 128

/**
 * The scenario a point runs: one cluster of identical hosts, the point's trace, loader, sampling
 * and export settings, its allocation policy, failure model and checkpoint model, and nothing else
 * that could move the cost. It runs once, from the point's seed, as scenario zero.
 */
fun GridPoint.scenario(): ScenarioSpec =
    ScenarioSpec(
        topology = topology(hosts),
        workload = workload(),
        allocationPolicy = allocationPolicy.spec,
        exportModel =
            ExportSpec(
                exportInterval = exportIntervalMinutes.minutes,
                printFrequency = null,
                filesToExport = tables.files,
            ),
        failureModel = failureModel.spec,
        checkpointModel = checkpointModel.spec,
        seed = seed.toLong(),
        id = 0,
    )

/** The trace's path is resolved under the traces root of the run, which for a synthetic trace is where it was generated. */
private fun GridPoint.workload(): WorkloadSpec {
    val source = UriReference(workload.path)
    return if (workload.efficient) {
        EfficientTraceWorkloadSpec(source = source, sampleFraction = sampleFraction)
    } else {
        TraceWorkloadSpec(source = source, sampleFraction = sampleFraction)
    }
}

private fun topology(hosts: Int): TopologySpec =
    TopologySpec(
        listOf(
            DataCenterSpec(
                clusters =
                    listOf(
                        ClusterSpec(
                            hosts =
                                listOf(
                                    HostSpec(
                                        count = hosts,
                                        cpu = CpuSpec(coreCount = HOST_CORES, coreSpeed = HOST_CORE_GHZ.ghz),
                                        memory = MemorySpec(size = HOST_MEMORY_GIB.gib),
                                    ),
                                ),
                        ),
                    ),
            ),
        ),
    )
