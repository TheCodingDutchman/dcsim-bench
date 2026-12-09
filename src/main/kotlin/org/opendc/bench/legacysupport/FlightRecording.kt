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

import org.opendc.bench.probe.CodeComponent

private const val OPENDC2_WRITER_THREAD_PREFIX = "org.opendc.trace.util.parquet."

fun componentOfOpendc2(
    thread: String,
    frames: List<String>,
): CodeComponent =
    if (thread.startsWith(OPENDC2_WRITER_THREAD_PREFIX)) {
        CodeComponent.WRITING
    } else {
        frames.map(::componentOfOpendc2Frame).firstOrNull { it != CodeComponent.OTHER } ?: CodeComponent.OTHER
    }

private fun componentOfOpendc2Frame(frame: String): CodeComponent =
    when {
        frame.startsWith("org.opendc.compute.simulator.telemetry.parquet.") -> CodeComponent.WRITING
        frame.startsWith("org.opendc.compute.simulator.telemetry.") -> CodeComponent.COLLECTING
        frame.startsWith("org.opendc.trace.util.parquet.exporter.") -> CodeComponent.WRITING
        frame.startsWith("org.opendc.trace.") && "Writer" in frame -> CodeComponent.WRITING
        frame.startsWith("org.opendc.trace.") -> CodeComponent.LOADING
        frame.startsWith("org.opendc.compute.workload.") -> CodeComponent.LOADING
        frame.startsWith("org.opendc.compute.topology.") -> CodeComponent.LOADING
        frame.startsWith("org.opendc.compute.carbon.") -> CodeComponent.LOADING
        frame.startsWith("org.opendc.experiments.base.experiment.") -> CodeComponent.LOADING
        frame.startsWith("org.opendc.simulator.") -> CodeComponent.SIMULATING
        frame.startsWith("org.opendc.compute.simulator.") -> CodeComponent.SIMULATING
        frame.startsWith("org.opendc.compute.failure.") -> CodeComponent.SIMULATING
        frame.startsWith("org.opendc.experiments.base.runner.") -> CodeComponent.SIMULATING
        else -> CodeComponent.OTHER
    }
