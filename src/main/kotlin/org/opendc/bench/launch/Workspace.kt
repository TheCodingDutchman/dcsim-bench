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

import org.opendc.bench.run.OUTPUT_DIR
import org.opendc.bench.run.PEAK_MEMORY_FILE
import org.opendc.bench.run.REQUEST_FILE
import org.opendc.bench.run.RunRequest
import org.opendc.bench.run.SIMULATED_FILE
import org.opendc.sdk.model.experiment.ScenarioSpec
import org.opendc.sdk.model.serialization.SdkJson
import java.nio.file.Files
import java.nio.file.Path

const val RECORDING_FILE = "recording.jfr"
const val RECORDING_REPOSITORY_DIR = "jfr"
const val RUN_LOG_FILE = "run.log"

/**
 * One point's directory: the request, what the run leaves beside it, where the recording and its
 * chunk repository land, and the log the run's output streams into while it runs.
 */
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

/**
 * Writes the request for [scenario] into [dir], its trace resolving under [tracesRoot], with every path
 * absolute since the run starts in [dir]. What a killed attempt left there is removed first.
 */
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
