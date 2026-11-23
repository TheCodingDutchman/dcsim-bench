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

import org.opendc.bench.run.EXIT_OK
import org.opendc.bench.run.OUTPUT_DIR
import org.opendc.bench.run.PEAK_MEMORY_FILE
import org.opendc.bench.run.PeakMemory
import org.opendc.bench.run.RunRequest
import org.opendc.bench.run.SIMULATED_FILE
import org.opendc.bench.run.Simulated
import org.opendc.sdk.model.resource.UriReference
import org.opendc.sdk.model.scenario.ScenarioSpec
import org.opendc.sdk.model.serialization.SdkJson
import org.opendc.sdk.model.workload.EfficientTraceWorkloadSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Stands in for the real run in tests: reads the request its argument names, holds some heap, leaves
 * output, sleeps, then leaves the simulated seconds of a clean exit and the peak report beside the
 * request, and exits as told.
 *
 * `STUB_ALLOC_MB`, `STUB_SLEEP_MS`, `STUB_LOG_LINES` and `STUB_EXIT` in the environment shape the run;
 * `STUB_SIMULATED=0` leaves the simulated seconds out, as no real run that exits cleanly does.
 *
 * Like a real run, it fails with [NO_TRACE] when the trace of its scenario is not where the request says.
 */
object StubRun {
    const val SIMULATE_SECONDS = 0.25

    const val NO_TRACE = 24

    const val OUTPUT_BYTES = 16

    /** The heap a run holds unless `STUB_ALLOC_MB` says otherwise. */
    const val HELD_MB = 64

    val PEAK = PeakMemory.Measured(residentMb = 100.0, liveHeapMb = 50.0)

    @JvmStatic
    fun main(args: Array<String>) {
        val request = Path.of(args.single())
        val body = SdkJson.json.decodeFromString(RunRequest.serializer(), Files.readString(request))

        if (!Files.isRegularFile(Path.of(body.inputs, traceOf(body.scenario), "tasks.parquet"))) {
            exitProcess(NO_TRACE)
        }

        val held = ArrayList<ByteArray>()
        repeat(setting("STUB_ALLOC_MB", HELD_MB)) { held += ByteArray(1 shl 20) }
        System.gc()

        repeat(setting("STUB_LOG_LINES", 0)) { println("stub log line $it") }
        val output = Files.createDirectories(request.resolveSibling(OUTPUT_DIR))
        Files.write(output.resolve("stub.bin"), ByteArray(OUTPUT_BYTES))
        Thread.sleep(setting("STUB_SLEEP_MS", 300).toLong())

        val exit = setting("STUB_EXIT", EXIT_OK)
        if (exit == EXIT_OK && setting("STUB_SIMULATED", 1) == 1) {
            val simulated = SdkJson.json.encodeToString(Simulated.serializer(), Simulated(SIMULATE_SECONDS))
            Files.writeString(request.resolveSibling(SIMULATED_FILE), simulated)
        }
        Files.writeString(request.resolveSibling(PEAK_MEMORY_FILE), SdkJson.json.encodeToString(PeakMemory.serializer(), PEAK))

        // Keeps the held heap reachable until the exit
        check(held.isNotEmpty())
        exitProcess(exit)
    }

    private fun setting(
        name: String,
        default: Int,
    ): Int = System.getenv(name)?.toInt() ?: default

    private fun traceOf(scenario: ScenarioSpec): String {
        val source =
            when (val workload = scenario.workload) {
                is TraceWorkloadSpec -> workload.source
                is EfficientTraceWorkloadSpec -> workload.source
                else -> error("not a trace: $workload")
            }
        return (source as UriReference).uri
    }
}
