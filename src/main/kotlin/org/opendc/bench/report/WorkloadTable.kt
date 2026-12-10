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

package org.opendc.bench.report

import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.trace.TraceShape

/** One CSV row for each trace of a grid, with its properties, to join to the results on the column `trace`. */
object WorkloadTable {
    private val COLUMNS =
        listOf(
            "trace", "generated", "loader", "tasks", "fragments", "span_s", "task_seconds", "task_minutes", "tasks_at_once",
            "cores", "steady", "staggered", "gpu",
        )

    val HEADER = COLUMNS.joinToString(",")

    /** A stored trace leaves the properties of a synthetic trace empty. */
    fun row(
        workload: PointWorkload,
        shape: TraceShape,
    ): String {
        val trace = workload.synthetic
        val known =
            listOf(
                workload.name,
                (trace != null).toString(),
                if (workload.efficient) "efficient-trace" else "trace",
                shape.tasks.toString(),
                shape.fragments.toString(),
                shape.spanSeconds.toString(),
            )

        val properties =
            if (trace == null) {
                List(COLUMNS.size - known.size) { "" }
            } else {
                listOf(trace.taskSeconds, trace.taskMinutes, trace.tasksAtOnce, trace.cores, trace.steady, trace.staggered, trace.gpu)
                    .map { it.toString() }
            }

        return (known + properties).joinToString(",")
    }
}
