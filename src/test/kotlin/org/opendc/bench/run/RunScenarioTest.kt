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

package org.opendc.bench.run

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.Fixtures
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.dsl.ghz
import org.opendc.sdk.model.dsl.gib
import org.opendc.sdk.model.dsl.hours
import org.opendc.sdk.model.dsl.mhz
import org.opendc.sdk.model.dsl.mib
import org.opendc.sdk.model.dsl.minutes
import org.opendc.sdk.model.dsl.ms
import org.opendc.sdk.model.dsl.scenario
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.resource.UriReference
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.serialization.SdkJson
import org.opendc.sdk.model.telemetry.ExportSpec
import org.opendc.sdk.model.telemetry.OutputFileSpec
import org.opendc.sdk.model.workload.InlineWorkloadSpec
import org.opendc.sdk.model.workload.TaskFragmentSpec
import org.opendc.sdk.model.workload.TaskSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import java.nio.file.Files
import java.nio.file.Path

/**
 * All the measured JVM tells the profiler is the code it exits with and the files beside its request,
 * so every way a run ends has to leave the ones the profiler reads.
 */
class RunScenarioTest {
    @TempDir
    lateinit var dir: Path

    private val tenMinutes = (10 * 60 * 1000).ms

    private val oneTask: ScenarioSpec =
        scenario {
            topology {
                datacenter {
                    cluster(name = "C01") {
                        host(name = "H01") {
                            cpu(coreCount = 1, coreSpeed = 2000.mhz)
                            memory(size = 1.gib)
                        }
                    }
                }
            }
            workload(
                InlineWorkloadSpec(
                    listOf(
                        TaskSpec(
                            id = 0,
                            submissionTime = 0.ms,
                            duration = tenMinutes,
                            cpuCoreCount = 1,
                            cpuCapacity = 1000.mhz,
                            memory = 0.mib,
                            fragments = listOf(TaskFragmentSpec(duration = tenMinutes, cpuUsage = 1000.mhz)),
                        ),
                    ),
                ),
            )
            exportModel = ExportSpec(exportInterval = 1.minutes, printFrequency = null, filesToExport = listOf(OutputFileSpec.HOST))
            id = 0
        }

    /** A public trace on eight of the hosts a grid generates, where failures and checkpoints have work to act on. */
    private val failingTrace: ScenarioSpec =
        scenario {
            topology {
                datacenter {
                    cluster(name = "C01") {
                        host(count = 8) {
                            cpu(coreCount = 16, coreSpeed = 2.ghz)
                            memory(size = 128.gib)
                        }
                    }
                }
            }
            workload(TraceWorkloadSpec(source = UriReference("bitbrains-small")))
            exportModel = ExportSpec(exportInterval = 5.minutes, printFrequency = null, filesToExport = listOf(OutputFileSpec.HOST))
            failureModel = PrefabFailureSpec(FailurePrefabSpec.G5k06Exp)
            checkpointModel = CheckpointModelSpec(interval = 1.hours, duration = 5.minutes)
            id = 0
        }

    private fun request(
        scenario: ScenarioSpec,
        inputs: Path = dir,
    ): Path {
        val file = dir.resolve(REQUEST_FILE)
        Files.writeString(file, SdkJson.json.encodeToString(RunRequest.serializer(), RunRequest(scenario, inputs = inputs.toString())))
        return file
    }

    private fun assertPeakReported() {
        val report = dir.resolve(PEAK_MEMORY_FILE)
        assertTrue(Files.exists(report), "the peak report is written however the run ends")
        if (OS.LINUX.isCurrentOs) {
            val peak = peakMemoryOf(Files.readString(report))
            assertTrue(peak is PeakMemory.Measured, peak.toString())
        }
    }

    @Test
    fun `a valid run simulates once and leaves its seconds and its parquet`() {
        assertEquals(EXIT_OK, runScenario(request(oneTask)))

        val simulated = SdkJson.json.decodeFromString(Simulated.serializer(), Files.readString(dir.resolve(SIMULATED_FILE)))
        assertTrue(simulated.seconds > 0.0, simulated.toString())
        val host = dir.resolve(OUTPUT_DIR).resolve("raw-output/0/seed=0/host.parquet")
        assertTrue(Files.size(host) > 0, host.toString())
        assertPeakReported()
    }

    @Test
    fun `a trace under a prefab failure model and a checkpoint model simulates to its end`() {
        assertEquals(EXIT_OK, runScenario(request(failingTrace, inputs = Fixtures.TRACES)))

        assertTrue(Files.exists(dir.resolve(SIMULATED_FILE)), "the run returned from simulate()")
        val host = dir.resolve(OUTPUT_DIR).resolve("raw-output/0/seed=0/host.parquet")
        assertTrue(Files.size(host) > 0, host.toString())
        assertPeakReported()
    }

    @Test
    fun `a scenario that does not validate is an invalid spec and simulates nothing`() {
        assertEquals(EXIT_INVALID_SPEC, runScenario(request(oneTask.copy(maxNumFailures = 0))))

        assertFalse(Files.exists(dir.resolve(SIMULATED_FILE)))
        assertFalse(Files.exists(dir.resolve(OUTPUT_DIR)))
        assertPeakReported()
    }

    @Test
    fun `a trace missing under the inputs is a simulation error`() {
        val missing = oneTask.copy(workload = TraceWorkloadSpec(source = UriReference("missing")))

        assertEquals(EXIT_SIMULATION_ERROR, runScenario(request(missing)))

        assertFalse(Files.exists(dir.resolve(SIMULATED_FILE)))
        assertPeakReported()
    }

    @Test
    fun `a garbage request is an invalid spec`() {
        val file = dir.resolve(REQUEST_FILE)
        Files.writeString(file, "not a request")

        assertEquals(EXIT_INVALID_SPEC, runScenario(file))
        assertPeakReported()
    }

    @Test
    fun `a missing request is an invalid spec`() {
        assertEquals(EXIT_INVALID_SPEC, runScenario(dir.resolve(REQUEST_FILE)))
        assertPeakReported()
    }

    @Test
    fun `exit codes map to the reasons a row prints, any other code being unknown`() {
        assertEquals(ExitReason.OK, exitReasonOf(0))
        assertEquals(ExitReason.INVALID_SPEC, exitReasonOf(20))
        assertEquals(ExitReason.SIMULATION_ERROR, exitReasonOf(21))
        assertEquals(ExitReason.OOM, exitReasonOf(3))
        assertEquals(ExitReason.UNKNOWN, exitReasonOf(1))
        assertEquals(ExitReason.UNKNOWN, exitReasonOf(137))
    }
}
