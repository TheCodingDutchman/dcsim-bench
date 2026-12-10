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

import kotlinx.serialization.Serializable
import mu.KotlinLogging
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.serialization.SdkJson
import org.opendc.sdk.runner.OpenDC
import org.opendc.sdk.runner.provision.FileSystemResourceProvisioner
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private val logger = KotlinLogging.logger {}

private const val NANOS_PER_SECOND = 1e9

fun main(args: Array<String>): Unit = exitProcess(runScenario(Path.of(args.single())))

fun runScenario(file: Path): Int {
    val code = simulate(file)
    writePeakMemory(file.resolveSibling(PEAK_MEMORY_FILE))
    return code
}

private fun simulate(file: Path): Int {
    val request =
        try {
            SdkJson.json.decodeFromString(RunRequest.serializer(), Files.readString(file))
        } catch (e: IOException) {
            logger.error(e) { "The request at $file could not be read" }
            return EXIT_INVALID_SPEC
        } catch (e: IllegalArgumentException) {
            logger.error(e) { "The request at $file could not be decoded" }
            return EXIT_INVALID_SPEC
        }

    val issues = request.scenario.validate()
    if (issues.isNotEmpty()) {
        logger.error { "The scenario does not validate: ${issues.joinToString { "${it.path} ${it.message}" }}" }
        return EXIT_INVALID_SPEC
    }

    return try {
        val openDc =
            OpenDC
                .builder()
                .provisioner(FileSystemResourceProvisioner(Path.of(request.inputs)))
                .output(file.resolveSibling(OUTPUT_DIR))
                .parallelism(1)
                .build()

        val started = System.nanoTime()
        openDc.simulate(request.scenario)
        val simulated = Simulated(seconds = (System.nanoTime() - started) / NANOS_PER_SECOND)

        Files.writeString(file.resolveSibling(SIMULATED_FILE), SdkJson.json.encodeToString(Simulated.serializer(), simulated))
        EXIT_OK
    } catch (e: Throwable) {
        logger.error(e) { "The simulation failed" }
        EXIT_SIMULATION_ERROR
    }
}

/**
 * @property inputs The absolute path of the traces root, which the scenario's trace paths resolve under.
 */
@Serializable
data class RunRequest(
    val scenario: ScenarioSpec,
    val inputs: String,
)
