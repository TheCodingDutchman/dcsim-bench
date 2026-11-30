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

import mu.KotlinLogging
import org.opendc.bench.legacysupport.convertScenarioSpecToOpendc2Experiment
import org.opendc.bench.legacysupport.convertTopologySpecToOpendc2
import org.opendc.bench.run.OUTPUT_DIR
import org.opendc.bench.run.PEAK_MEMORY_FILE
import org.opendc.bench.run.REQUEST_FILE
import org.opendc.bench.run.RunRequest
import org.opendc.bench.run.SIMULATED_FILE
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.serialization.SdkJson
import java.nio.file.Files
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

const val RECORDING_FILE = "recording.jfr"
const val RECORDING_REPOSITORY_DIR = "jfr"
const val RUN_LOG_FILE = "run.log"
const val OPENDC2_TOPOLOGY_FILE = "topology.json"

data class Workspace(
    val dir: Path,
    val request: Path,
    val outputDir: Path,
    val simulated: Path,
    val peakMemory: Path,
    val recording: Path,
    val recordingRepository: Path,
    val log: Path,
)

fun prepareWorkspace(
    scenario: ScenarioSpec,
    tracesRoot: Path,
    dir: Path,
): Workspace {
    val root = dir.toAbsolutePath()
    root.toFile().deleteRecursively()
    Files.createDirectories(root)

    val request = root.resolve(REQUEST_FILE)
    val body = RunRequest(scenario = scenario, inputs = tracesRoot.toAbsolutePath().normalize().toString())
    Files.writeString(request, SdkJson.json.encodeToString(RunRequest.serializer(), body))

    return Workspace(
        dir = root,
        request = request,
        outputDir = root.resolve(OUTPUT_DIR),
        simulated = root.resolve(SIMULATED_FILE),
        peakMemory = root.resolve(PEAK_MEMORY_FILE),
        recording = root.resolve(RECORDING_FILE),
        recordingRepository = root.resolve(RECORDING_REPOSITORY_DIR),
        log = root.resolve(RUN_LOG_FILE),
    )
}

fun prepareOpenDC2Workspace(
    scenario: ScenarioSpec,
    tracesRoot: Path,
    dir: Path,
): Workspace {
    val root = dir.toAbsolutePath()
    root.toFile().deleteRecursively()
    Files.createDirectories(root)

    val topology = root.resolve(OPENDC2_TOPOLOGY_FILE)
    // TODO: Support carbon traces
    Files.writeString(topology, convertTopologySpecToOpendc2(scenario.topology, null).toString())

    val request = root.resolve(REQUEST_FILE)
    val outputDir = root.resolve(OUTPUT_DIR)

    // TODO: Support failure traces
    Files.writeString(
        request,
        convertScenarioSpecToOpendc2Experiment(
            scenario,
            outputDir.toString(),
            topology.toString(),
            tracesRoot.toString(),
            null
        ).toString()
    )

    return Workspace(
        dir = root,
        request = request,
        outputDir = outputDir,
        simulated = root.resolve(SIMULATED_FILE),
        peakMemory = root.resolve(PEAK_MEMORY_FILE),
        recording = root.resolve(RECORDING_FILE),
        recordingRepository = root.resolve(RECORDING_REPOSITORY_DIR),
        log = root.resolve(RUN_LOG_FILE),
    )
}
