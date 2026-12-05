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
import mu.KotlinLogging
import org.opendc.bench.run.EXIT_INVALID_SPEC
import org.opendc.bench.run.EXIT_OK
import org.opendc.bench.run.EXIT_SIMULATION_ERROR
import org.opendc.bench.run.PEAK_MEMORY_FILE
import org.opendc.bench.run.SIMULATED_FILE
import org.opendc.bench.run.Simulated
import org.opendc.bench.run.writePeakMemory
import org.opendc.experiments.base.experiment.getScenarios
import org.opendc.experiments.base.runner.runScenario
import org.opendc.experiments.base.runner.setupOutputFolderStructure
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

private val logger = KotlinLogging.logger {}

private const val NANOS_PER_SECOND = 1e9

fun main(args: Array<String>): Unit = exitProcess(runSimulation(Path.of(args.single())))

fun runSimulation(file: Path): Int {
    val code = simulate(file)
    writePeakMemory(file.resolveSibling(PEAK_MEMORY_FILE))
    return code
}

private fun simulate(file: Path): Int {
    logger.info { "Starting simulation for ${file.fileName}" }

    val scenarios =
        try {
            getScenarios(file.toFile())
        } catch (e: Throwable) {
            logger.error(e) { "Failed to read scenarios" }
            return EXIT_INVALID_SPEC
        }

    if (scenarios.size != 1) {
        logger.error { "Scenario file does not contain exactly 1 scenario" }
        return EXIT_INVALID_SPEC
    }
    val scenario = scenarios.first()

    setupOutputFolderStructure(scenario.outputFolder)

    return try {
        val started = System.nanoTime()
        runScenario(scenario, scenario.initialSeed.toLong())
        val simulated = Simulated(seconds = (System.nanoTime() - started) / NANOS_PER_SECOND)

        Files.writeString(file.resolveSibling(SIMULATED_FILE), Json.encodeToString(Simulated.serializer(), simulated))
        EXIT_OK
    } catch (e: Throwable) {
        logger.error(e) { "The simulation failed" }
        EXIT_SIMULATION_ERROR
    }
}
