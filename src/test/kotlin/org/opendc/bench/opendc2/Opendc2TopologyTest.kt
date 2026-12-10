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
import org.opendc.sdk.model.dsl.ghz
import org.opendc.sdk.model.dsl.gib
import org.opendc.sdk.model.dsl.kibps
import org.opendc.sdk.model.dsl.kwh
import org.opendc.sdk.model.dsl.mhz
import org.opendc.sdk.model.dsl.watts
import org.opendc.sdk.model.topology.BatterySpec
import org.opendc.sdk.model.topology.ClusterSpec
import org.opendc.sdk.model.topology.ConstantVirtualizationOverheadSpec
import org.opendc.sdk.model.topology.CpuSpec
import org.opendc.sdk.model.topology.DataCenterSpec
import org.opendc.sdk.model.topology.FixedSharePolicySpec
import org.opendc.sdk.model.topology.GpuSpec
import org.opendc.sdk.model.topology.HostSpec
import org.opendc.sdk.model.topology.MemorySpec
import org.opendc.sdk.model.topology.PowerSourceSpec
import org.opendc.sdk.model.topology.SingleBatteryPolicySpec
import org.opendc.sdk.model.topology.SqrtPowerModelSpec
import org.opendc.sdk.model.topology.TopologySpec

class Opendc2TopologyTest {
    private val host = HostSpec(count = 16, cpu = CpuSpec(coreCount = 16, coreSpeed = 2.ghz), memory = MemorySpec(size = 128.gib))

    /** The real run on OpenDC 2 in PointRunTest reads this file, for a host count of its own. */
    @Test
    fun `the hosts of a point become one cluster, with each quantity under its unit`() {
        val expected =
            """
            {
              "clusters": [
                {
                  "name": "Cluster",
                  "count": 1,
                  "hosts": [
                    {
                      "name": "Host",
                      "count": 16,
                      "cpu": {
                        "coreCount": 16, "coreSpeed": "2000.0 MHz", "count": 1,
                        "vendor": "unknown", "modelName": "unknown", "arch": "unknown"
                      },
                      "memory": {
                        "memorySize": "131072.0 MiB", "memorySpeed": "-1.0 MHz",
                        "vendor": "unknown", "modelName": "unknown", "arch": "unknown"
                      },
                      "cpuPowerModel": { "modelType": "linear", "idlePower": "200.0 W", "maxPower": "400.0 W" },
                      "cpuDistributionPolicy": { "type": "MAX_MIN_FAIRNESS" }
                    }
                  ]
                }
              ]
            }
            """

        assertEquals(json(expected), topologyOf(host).toOpendc2Topology())
    }

    @Test
    fun `a quantity of many digits is written without an exponent`() {
        val memory = hostOf(host.copy(memory = MemorySpec(size = (64 * 1024 * 1024).gib))).getValue("memory").jsonObject

        assertEquals(json("\"68719476736 MiB\""), memory["memorySize"])
    }

    @Test
    fun `a host that a grid point cannot hold is not passed on`() {
        val gpu =
            GpuSpec(
                coreCount = 5120,
                coreSpeed = 1500.mhz,
                memory = 24.gib,
                memoryBandwidth = 1000.kibps,
                virtualizationOverhead = ConstantVirtualizationOverheadSpec(percentageOverhead = 0.05),
            )
        val withGpu = host.copy(gpu = gpu)
        val withCurvedPower = host.copy(cpuPowerModel = SqrtPowerModelSpec(maxPower = 400.watts, idlePower = 200.watts))
        val withFixedShares = host.copy(cpuDistribution = FixedSharePolicySpec(shareRatio = 0.5))

        for (other in listOf(withGpu, withCurvedPower, withFixedShares)) {
            assertThrows(IllegalArgumentException::class.java) { topologyOf(other).toOpendc2Topology() }
        }
    }

    @Test
    fun `OpenDC 2 has no datacenters, so only one can be passed on, and neither its power source nor a battery`() {
        val cluster = ClusterSpec(hosts = listOf(host))
        val battery = BatterySpec(capacity = 10.kwh, chargingSpeed = 1000.watts, policy = SingleBatteryPolicySpec(carbonThreshold = 100.0))

        val two = TopologySpec(listOf(DataCenterSpec(clusters = listOf(cluster)), DataCenterSpec(clusters = listOf(cluster))))
        val limited = TopologySpec(listOf(DataCenterSpec(clusters = listOf(cluster), powerSource = PowerSourceSpec(maxPower = 5000.watts))))
        val charged = TopologySpec(listOf(DataCenterSpec(clusters = listOf(cluster), battery = battery)))

        for (topology in listOf(two, limited, charged)) {
            assertThrows(IllegalArgumentException::class.java) { topology.toOpendc2Topology() }
        }
    }

    private fun topologyOf(host: HostSpec) = TopologySpec(listOf(DataCenterSpec(clusters = listOf(ClusterSpec(hosts = listOf(host))))))

    private fun hostOf(host: HostSpec): JsonObject {
        val cluster = topologyOf(host).toOpendc2Topology().getValue("clusters").jsonArray.single().jsonObject
        return cluster.getValue("hosts").jsonArray.single().jsonObject
    }

    private fun json(text: String) = Json.parseToJsonElement(text)
}
