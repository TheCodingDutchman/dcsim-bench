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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.opendc.sdk.model.topology.ClusterSpec
import org.opendc.sdk.model.topology.CpuSpec
import org.opendc.sdk.model.topology.HostSpec
import org.opendc.sdk.model.topology.LinearPowerModelSpec
import org.opendc.sdk.model.topology.MaxMinFairnessPolicySpec
import org.opendc.sdk.model.topology.MemorySpec
import org.opendc.sdk.model.topology.PowerModelSpec
import org.opendc.sdk.model.topology.PowerSourceSpec
import org.opendc.sdk.model.topology.TopologySpec

/**
 * The topology file of OpenDC 2 for this topology.
 *
 * Only what the topology of a grid point holds is passed on.
 * That is one datacenter with the default power source and no battery, which OpenDC 2 reads as its clusters,
 * and hosts without a GPU that have a linear power model and share their cores by max-min fairness.
 *
 * @throws IllegalArgumentException for a topology that holds anything else.
 */
fun TopologySpec.toOpendc2Topology(): JsonObject {
    val dataCenter = datacenters.orEmpty().singleOrNull()
    requireNotNull(dataCenter) { "OpenDC 2 simulates one datacenter, and the topology has ${datacenters.orEmpty().size}" }
    require(dataCenter.powerSource == PowerSourceSpec()) { "the power source of a datacenter is not passed on to OpenDC 2" }
    require(dataCenter.battery == null) { "the battery of a datacenter is not passed on to OpenDC 2" }

    return buildJsonObject {
        putJsonArray("clusters") { dataCenter.clusters.forEach { add(it.toOpendc2()) } }
    }
}

private fun ClusterSpec.toOpendc2(): JsonObject =
    buildJsonObject {
        put("name", name)
        put("count", count)
        putJsonArray("hosts") { hosts.forEach { add(it.toOpendc2()) } }
    }

private fun HostSpec.toOpendc2(): JsonObject {
    require(gpu == null) { "a GPU is not passed on to OpenDC 2" }
    require(cpuDistribution == MaxMinFairnessPolicySpec) { "only max-min fairness between the tasks of a host is passed on to OpenDC 2" }

    return buildJsonObject {
        put("name", name)
        put("count", count)
        put("cpu", cpu.toOpendc2())
        put("memory", memory.toOpendc2())
        put("cpuPowerModel", cpuPowerModel.toOpendc2())
        putJsonObject("cpuDistributionPolicy") { put("type", "MAX_MIN_FAIRNESS") }
    }
}

private fun CpuSpec.toOpendc2(): JsonObject =
    buildJsonObject {
        put("coreCount", coreCount)
        put("coreSpeed", quantity(coreSpeed.toMHz(), "MHz"))
        put("count", count)
        put("vendor", vendor)
        put("modelName", modelName)
        put("arch", architecture)
    }

private fun MemorySpec.toOpendc2(): JsonObject =
    buildJsonObject {
        put("memorySize", quantity(size.toMiB(), "MiB"))
        put("memorySpeed", quantity(speed.toMHz(), "MHz"))
        put("vendor", vendor)
        put("modelName", modelName)
        put("arch", architecture)
    }

private fun PowerModelSpec.toOpendc2(): JsonObject {
    require(this is LinearPowerModelSpec) { "only a linear power model is passed on to OpenDC 2" }

    return buildJsonObject {
        put("modelType", "linear")
        put("idlePower", quantity(idlePower.toWatts(), "W"))
        put("maxPower", quantity(maxPower.toWatts(), "W"))
    }
}

/**
 * A number with its unit, as OpenDC 2 reads a quantity. It warns about a number without a unit.
 * The number has no exponent, because OpenDC 2 does not read every way of writing one.
 */
private fun quantity(
    value: Double,
    unit: String,
): String = "${value.toBigDecimal().toPlainString()} $unit"
