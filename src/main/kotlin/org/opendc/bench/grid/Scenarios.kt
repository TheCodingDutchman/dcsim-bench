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
import org.opendc.sdk.model.resource.ResourceReference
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

const val HOST_CORES = 16

const val HOST_CORE_GHZ = 2

private const val HOST_MEMORY_GIB = 128

/** Leaves the trace's path relative, for the run to resolve under its traces root. */
fun GridPoint.scenario(): ScenarioSpec = scenario(UriReference(workload.path))

fun GridPoint.scenario(source: ResourceReference): ScenarioSpec =
    ScenarioSpec(
        topology = topology(hosts),
        workload = workload(source),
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

private fun GridPoint.workload(source: ResourceReference): WorkloadSpec =
    if (workload.efficient) {
        EfficientTraceWorkloadSpec(source = source, sampleFraction = sampleFraction)
    } else {
        TraceWorkloadSpec(source = source, sampleFraction = sampleFraction)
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
