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

package org.opendc.bench.synthetic

import mu.KotlinLogging
import org.opendc.bench.grid.PointWorkload
import java.nio.file.Path

private val logger = KotlinLogging.logger {}

private const val NANOS_PER_SECOND = 1e9

/**
 * Where the runs of a command find their traces. A stored trace is read where the traces are. A
 * synthetic trace is generated under [root] when a point first needs it, and stays there while the
 * next points use the same files. The points of one workload follow each other, so [root] holds
 * one trace at a time, and nothing once the command ends.
 *
 * @property stored The directory the paths of the stored traces are relative to.
 */
class GeneratedTraces(
    private val root: Path,
    private val stored: Path,
) : AutoCloseable {
    private var current: String? = null

    /** The directory the path of [workload] is relative to, with its trace there. */
    fun rootFor(workload: PointWorkload): Path {
        val trace = workload.synthetic ?: return stored

        if (trace.filesName != current) {
            root.toFile().deleteRecursively()
            current = null

            val started = System.nanoTime()
            writeTrace(trace, root.resolve(trace.filesName))
            current = trace.filesName

            val seconds = (System.nanoTime() - started) / NANOS_PER_SECOND
            logger.info { "Generated ${trace.filesName} in ${"%.1f".format(seconds)} s" }
        }

        return root
    }

    override fun close() {
        root.toFile().deleteRecursively()
    }
}
