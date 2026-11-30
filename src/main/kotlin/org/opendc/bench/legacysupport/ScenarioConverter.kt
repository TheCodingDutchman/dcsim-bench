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

package org.opendc.bench.legacysupport

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.opendc.sdk.model.failure.CustomFailureSpec
import org.opendc.sdk.model.failure.InlineTraceBasedFailureSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.failure.TraceBasedFailureSpec
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.telemetry.ColumnSelection
import org.opendc.sdk.model.telemetry.OnlyColumns
import org.opendc.sdk.model.telemetry.OutputFileSpec
import org.opendc.sdk.model.topology.AsymptoticPowerModelSpec
import org.opendc.sdk.model.topology.BestEffortPolicySpec
import org.opendc.sdk.model.topology.ConstantPowerModelSpec
import org.opendc.sdk.model.topology.ConstantVirtualizationOverheadSpec
import org.opendc.sdk.model.topology.CubicPowerModelSpec
import org.opendc.sdk.model.topology.DistributionPolicySpec
import org.opendc.sdk.model.topology.DoubleBatteryPolicySpec
import org.opendc.sdk.model.topology.EqualSharePolicySpec
import org.opendc.sdk.model.topology.FirstFitPolicySpec
import org.opendc.sdk.model.topology.FixedSharePolicySpec
import org.opendc.sdk.model.topology.LinearPowerModelSpec
import org.opendc.sdk.model.topology.MaxMinFairnessPolicySpec
import org.opendc.sdk.model.topology.MsePowerModelSpec
import org.opendc.sdk.model.topology.NoVirtualizationOverheadSpec
import org.opendc.sdk.model.topology.PowerModelSpec
import org.opendc.sdk.model.topology.RunningMeanPlusPolicySpec
import org.opendc.sdk.model.topology.RunningMeanPolicySpec
import org.opendc.sdk.model.topology.ShareBasedVirtualizationOverheadSpec
import org.opendc.sdk.model.topology.SingleBatteryPolicySpec
import org.opendc.sdk.model.topology.SqrtPowerModelSpec
import org.opendc.sdk.model.topology.SquarePowerModelSpec
import org.opendc.sdk.model.topology.TopologySpec
import org.opendc.sdk.model.workload.EfficientTraceWorkloadSpec
import org.opendc.sdk.model.workload.InlineWorkloadSpec
import org.opendc.sdk.model.workload.ScalingPolicySpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec

class ConversionException(message: String) : RuntimeException(message)

/**
 * Converts an OpenDC3 scenario specification to OpenDC2's format in JSON.
 * This function does not fully validate is completely valid for OpenDC2.
 * Paths passed to this function should follow OpenDC2's relative addressing.
 * @param scenarioSpec - OpenDC3 scenario
 * @param outputPath - where the output files from the simulation should be stored
 * @param topologyFilePath - the path to the JSON file containing the topology. Can be created using the `convertTopologySpecToJson` funcion.
 * @param workloadTraceDirPath - the path containing the workload trace files
 * @param failureTracePath - the path to the failure trace
 */
fun convertScenarioSpecToOpendc2Experiment(
    scenarioSpec: ScenarioSpec,
    outputPath: String,
    topologyFilePath: String,
    workloadTraceDirPath: String,
    failureTracePath: String?
): JsonObject = buildJsonObject {
    put("name", scenarioSpec.name)
    put("outputFolder", outputPath)
    putJsonArray("topologies") {
        addJsonObject {
            put("pathToFile", topologyFilePath)
        }
    }

    putJsonArray("workloads") {
        addJsonObject {
            when (val workload = scenarioSpec.workload) {
                is TraceWorkloadSpec -> {
                    put("pathToFile", workloadTraceDirPath)
                    put("type", "ComputeWorkload")
                    put("sampleFraction", workload.sampleFraction)
                    put("submissionTime", workload.submissionTime)
                    put("deferAll", workload.deferAll)
                    put(
                        "scalingPolicy",
                        when (workload.scalingPolicy) {
                            ScalingPolicySpec.NoDelay -> "NoDelay"
                            ScalingPolicySpec.Perfect -> "Perfect"
                        }
                    )
                }

                is EfficientTraceWorkloadSpec -> {
                    put("pathToFile", workloadTraceDirPath)
                    put("type", "ComputeWorkload")
                    put("sampleFraction", workload.sampleFraction)
                    put("submissionTime", workload.submissionTime)
                    put("deferAll", workload.deferAll)
                    put(
                        "scalingPolicy",
                        when (workload.scalingPolicy) {
                            ScalingPolicySpec.NoDelay -> "NoDelay"
                            ScalingPolicySpec.Perfect -> "Perfect"
                        }
                    )
                }

                is InlineWorkloadSpec ->
                    throw ConversionException("OpenDC2 does not support inline workload specifications!")
            }
        }
    }

    putJsonArray("allocationPolicies") {
        addJsonObject {
            when (val allocationPolicy = scenarioSpec.allocationPolicy) {
                is PrefabAllocationPolicySpec -> {
                    put("type", "prefab")
                    put("policyName", allocationPolicy.prefabName.name)
                }

                else -> throw ConversionException("Custom allocation policies are currently not supported by this converter!")
            }
        }
    }

    putJsonArray("failureModels") {
        addJsonObject {
            when (val failureModel = scenarioSpec.failureModel) {
                is NoFailureSpec -> {
                    put("type", "no")
                }

                is PrefabFailureSpec -> {
                    put("type", "prefab")
                    put("prefabName", failureModel.prefabName.name)
                }

                is TraceBasedFailureSpec -> {
                    if (failureTracePath == null)
                        throw ConversionException("Failure model is trace based, but no path provided to trace!")

                    put("type", "trace-based")
                    put("pathToFile", failureTracePath)
                    put("repeat", failureModel.repeat)
                }

                is InlineTraceBasedFailureSpec -> {
                    throw ConversionException("Inline failure traces are not supported by OpenDC2!")
                }

                is CustomFailureSpec -> {
                    throw ConversionException("Custom failure model is currently not supported by this converter!")
                }
            }
        }
    }

    if (scenarioSpec.checkpointModel != null) {
        val checkPointModel = scenarioSpec.checkpointModel!!
        putJsonArray("checkpointModels") {
            addJsonObject {
                put("checkpointInterval", checkPointModel.interval.toMs().toInt())
                put("checkpointDuration", checkPointModel.duration.toMs().toInt())
                put("checkpointIntervalScaling", checkPointModel.intervalScaling)
            }
        }
    }

    putJsonArray("exportModels") {
        addJsonObject {
            put("exportInterval", scenarioSpec.exportModel.exportInterval.toSec().toInt())
            put("printFrequency", scenarioSpec.exportModel.printFrequency)
            putJsonArray("filesToExport") {
                scenarioSpec.exportModel.filesToExport.forEach { file ->
                    if (
                        file == OutputFileSpec.BATTERY
                        || file == OutputFileSpec.HOST
                        || file == OutputFileSpec.POWER_SOURCE
                        || file == OutputFileSpec.SERVICE
                        || file == OutputFileSpec.TASK
                    ) {
                        add(Json.encodeToJsonElement(file))
                    }
                }
            }
            putJsonObject("computeExportConfig") {
                val exportConfig = scenarioSpec.exportModel.columns

                fun addExportColumns(key: String, columnSelection: ColumnSelection) {
                    putJsonArray(key) {
                        (columnSelection as OnlyColumns).columns.forEach { column ->
                            add(
                                Json.encodeToJsonElement(
                                    column
                                )
                            )
                        }
                    }
                }

                if (exportConfig.host is OnlyColumns) {
                    addExportColumns("hostExportColumns", exportConfig.host)
                }

                if (exportConfig.task is OnlyColumns) {
                    addExportColumns("taskExportColumns", exportConfig.task)
                }

                if (exportConfig.powerSource is OnlyColumns) {
                    addExportColumns("powerSourceExportColumns", exportConfig.powerSource)
                }

                if (exportConfig.battery is OnlyColumns) {
                    addExportColumns("batteryExportColumns", exportConfig.battery)
                }

                if (exportConfig.service is OnlyColumns) {
                    addExportColumns("serviceExportColumns", exportConfig.service)
                }
            }
        }
    }

    put("initialSeed", scenarioSpec.seed)
}

/**
 * Converts a OpenDC3 topology specification to the OpenDC2 format.
 * This function only accepts a specification using the `datacenters` key and which only contains a single datacenter.
 * @param topologySpec - the topology specification to convert
 * @param carbonTracePath - the path to a carbon trace, if any. Path should follow OpenDC2 relative addressing
 */
fun convertTopologySpecToOpendc2(
    topologySpec: TopologySpec,
    carbonTracePath: String?
): JsonObject = buildJsonObject {
    if (!topologySpec.clusters.isNullOrEmpty())
        throw ConversionException("Cannot convert legacy topology!")

    if (topologySpec.datacenters.isNullOrEmpty())
        throw ConversionException("Datacenters must not be null!")
    if (topologySpec.datacenters!!.size > 1)
        throw ConversionException("OpenDC2 converter does not support multiple datacenters!")

    val dc = topologySpec.datacenters!!.first()
    putJsonArray("clusters") {
        dc.clusters.forEach { cluster ->
            addJsonObject {
                put("name", cluster.name)

                putJsonArray("hosts") {
                    cluster.hosts.forEach { host ->
                        addJsonObject {
                            put("name", host.name)
                            put("count", host.count)

                            putJsonObject("cpu") {
                                put("coreCount", host.cpu.coreCount)
                                put("coreSpeed", host.cpu.coreSpeed.toMHz())
                                put("count", host.cpu.count)
                                put("vendor", host.cpu.vendor)
                                put("modelName", host.cpu.modelName)
                                put("arch", host.cpu.architecture)
                            }

                            putJsonObject("memory") {
                                put("memorySize", host.memory.size.toMiB())
                                put("memorySpeed", host.memory.speed.toMHz())
                                put("vendor", host.memory.vendor)
                                put("modelName", host.memory.modelName)
                                put("arch", host.memory.architecture)
                            }

                            if (host.gpu != null) {
                                val gpu = host.gpu!!
                                putJsonObject("gpu") {
                                    put("coreCount", gpu.coreCount)
                                    put("coreSpeed", gpu.coreSpeed.toMHz())
                                    put("count", gpu.count)
                                    put("memorySize", gpu.memory.toMiB())
                                    put("memoryBandwidth", gpu.memoryBandwidth.toKibps())
                                    put("vendor", gpu.vendor)
                                    put("modelName", gpu.modelName)
                                    put("architecture", gpu.architecture)

                                    putJsonObject("virtualizationOverHeadModel") {
                                        when (val virtualizationOverhead = gpu.virtualizationOverhead) {
                                            is NoVirtualizationOverheadSpec -> {
                                                put("type", "NONE")
                                            }

                                            is ConstantVirtualizationOverheadSpec -> {
                                                put("type", "CONSTANT")
                                                put(
                                                    "percentageOverhead",
                                                    virtualizationOverhead.percentageOverhead
                                                )
                                            }

                                            is ShareBasedVirtualizationOverheadSpec -> {
                                                put("type", "SHARE_BASED")
                                            }
                                        }
                                    }
                                }
                            }

                            put("cpuPowerModel", convertPowerModelToJson(host.cpuPowerModel))
                            put("gpuPowerModel", convertPowerModelToJson(host.gpuPowerModel))
                            put("cpuDistributionPolicy", convertDistributionPolicyToJson(host.cpuDistribution))
                            put("gpuDistributionPolicy", convertDistributionPolicyToJson(host.gpuDistribution))
                        }
                    }
                }

                if (cluster.powerSource != null) {
                    val powerSource = cluster.powerSource!!
                    putJsonObject("powerSource") {
                        put("name", powerSource.name)
                        put("maxPower", powerSource.maxPower.toWatts())
                        if (carbonTracePath != null) {
                            put("carbonTracePath", carbonTracePath)
                        }
                    }
                }

                if (cluster.battery != null) {
                    val battery = cluster.battery!!
                    putJsonObject("battery") {
                        put("name", battery.name)
                        put("capacity", battery.capacity.toKWh())
                        put("chargingSpeed", battery.chargingSpeed.toWatts())
                        put("initialCharge", battery.initialCharge.toKWh())

                        putJsonObject("batteryPolicy") {
                            when (val policy = battery.policy) {
                                is SingleBatteryPolicySpec -> {
                                    put("type", "single")
                                    put("carbonThreshold", policy.carbonThreshold)
                                }

                                is DoubleBatteryPolicySpec -> {
                                    put("type", "double")
                                    put("lowerThreshold", policy.lowerThreshold)
                                    put("upperThreshold", policy.upperThreshold)
                                }

                                is RunningMeanPolicySpec -> {
                                    put("type", "runningMean")
                                    put("startingThreshold", policy.startingThreshold)
                                    put("windowSize", policy.windowSize)
                                }

                                is RunningMeanPlusPolicySpec -> {
                                    put("type", "runningMeanPlus")
                                    put("startingThreshold", policy.startingThreshold)
                                    put("windowSize", policy.windowSize)
                                }
                            }
                        }

                        // Convert from kg to g
                        put("embodiedCarbon", battery.embodiedCarbon * 1000)
                        put("expectedLifetime", battery.expectedLifetime)
                    }
                }
            }
        }
    }
}

private fun convertPowerModelToJson(powerModel: PowerModelSpec): JsonObject = buildJsonObject {
    when (powerModel) {
        is ConstantPowerModelSpec -> {
            put("modelType", "constant")
            put("idlePower", powerModel.power.toWatts())
            put("maxPower", powerModel.power.toWatts())
            put("power", powerModel.power.toWatts())
        }

        is LinearPowerModelSpec -> {
            put("modelType", "linear")
            put("idlePower", powerModel.idlePower.toWatts())
            put("maxPower", powerModel.maxPower.toWatts())
        }

        is SquarePowerModelSpec -> {
            put("modelType", "square")
            put("idlePower", powerModel.idlePower.toWatts())
            put("maxPower", powerModel.maxPower.toWatts())
        }

        is CubicPowerModelSpec -> {
            put("modelType", "cubic")
            put("idlePower", powerModel.idlePower.toWatts())
            put("maxPower", powerModel.maxPower.toWatts())
        }

        is SqrtPowerModelSpec -> {
            put("modelType", "sqrt")
            put("idlePower", powerModel.idlePower.toWatts())
            put("maxPower", powerModel.maxPower.toWatts())
        }

        is MsePowerModelSpec -> {
            put("modelType", "mse")
            put("idlePower", powerModel.idlePower.toWatts())
            put("maxPower", powerModel.maxPower.toWatts())
            put("calibrationFactor", powerModel.calibrationFactor)
        }

        is AsymptoticPowerModelSpec -> {
            put("modelType", "asymptotic")
            put("idlePower", powerModel.idlePower.toWatts())
            put("maxPower", powerModel.maxPower.toWatts())
            put("asymUtil", powerModel.asymUtil)
            put("dvfs", powerModel.dvfs)
        }
    }
}

private fun convertDistributionPolicyToJson(distributionPolicy: DistributionPolicySpec): JsonObject = buildJsonObject {
    when (distributionPolicy) {
        is MaxMinFairnessPolicySpec -> {
            put("type", "MAX_MIN_FAIRNESS")
        }

        is BestEffortPolicySpec -> {
            put("type", "BST_EFFORT")
            put("updateIntervalLength", distributionPolicy.updateInterval.toMs())
        }

        is EqualSharePolicySpec -> {
            put("type", "EQUAL_SHARE")
        }

        is FirstFitPolicySpec -> {
            put("type", "FIRST_FIT")
        }

        is FixedSharePolicySpec -> {
            put("type", "FIXED_SHARE")
            put("shareRatio", distributionPolicy.shareRatio)
        }
    }
}
