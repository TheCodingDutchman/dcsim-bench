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

import kotlinx.serialization.json.Json
import mu.KotlinLogging
import org.opendc.experiments.base.experiment.getScenarios
import org.opendc.experiments.base.runner.runScenario
import org.opendc.experiments.base.runner.setupOutputFolderStructure
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private val logger = KotlinLogging.logger {}

private const val NANOS_PER_SECOND = 1e9

/** The run on OpenDC 2. Its request is an experiment file of OpenDC 2 that holds one scenario. */
fun main(args: Array<String>) {
    val experiment = Path.of(args.single())

    val code = simulate(experiment)
    writePeakMemory(experiment.resolveSibling(PEAK_MEMORY_FILE))
    exitProcess(code)
}

private fun simulate(experiment: Path): Int {
    val scenarios =
        try {
            getScenarios(experiment.toFile())
        } catch (e: IOException) {
            logger.error(e) { "The experiment at $experiment could not be read" }
            return EXIT_INVALID_SPEC
        } catch (e: IllegalArgumentException) {
            logger.error(e) { "The experiment at $experiment could not be decoded" }
            return EXIT_INVALID_SPEC
        }

    val scenario = scenarios.singleOrNull()
    if (scenario == null) {
        logger.error { "The experiment at $experiment holds ${scenarios.size} scenarios, and a run simulates one" }
        return EXIT_INVALID_SPEC
    }

    return try {
        setupOutputFolderStructure(scenario.outputFolder)

        val started = System.nanoTime()
        runScenario(scenario, scenario.initialSeed.toLong())
        val simulated = Simulated(seconds = (System.nanoTime() - started) / NANOS_PER_SECOND)

        Files.writeString(experiment.resolveSibling(SIMULATED_FILE), Json.encodeToString(Simulated.serializer(), simulated))
        EXIT_OK
    } catch (e: Throwable) {
        logger.error(e) { "The simulation failed" }
        EXIT_SIMULATION_ERROR
    }
}
