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

import kotlinx.serialization.Serializable
import org.opendc.bench.grid.HOST_CORES
import org.opendc.bench.trace.TraceShape

const val DEFAULT_TASK_MINUTES = 60
const val DEFAULT_TASKS_AT_ONCE = 1000
const val DEFAULT_CORES = 1

/** Where every generated trace starts: 2024-01-01 00:00 UTC, in epoch milliseconds. */
const val START_MS = 1_704_067_200_000L

private const val MS_PER_MINUTE = 60_000L
private const val MS_PER_SECOND = 1000.0

/**
 * The properties of generated traces, each a list. A grid entry with these stands for one trace
 * for each combination of the values, and each trace is a workload of its own.
 *
 * Give the fragments either as a total, spread evenly over the tasks, or per task.
 */
@Serializable
data class SyntheticSweep(
    val tasks: List<Int>,
    val fragments: List<Long>? = null,
    val fragmentsPerTask: List<Int>? = null,
    val taskMinutes: List<Int> = listOf(DEFAULT_TASK_MINUTES),
    val tasksAtOnce: List<Int> = listOf(DEFAULT_TASKS_AT_ONCE),
    val cores: List<Int> = listOf(DEFAULT_CORES),
    val steady: List<Boolean> = listOf(false),
    val staggered: List<Boolean> = listOf(false),
    val gpu: List<Boolean> = listOf(false),
    val efficient: List<Boolean> = listOf(false),
) {
    /** How many traces [traces] returns, without building them. */
    fun count(): Long = lists().values.fold(1L) { count, values -> count * values.size }

    /** One trace per combination, the first property varying slowest and the loader fastest. */
    fun traces(entry: String): List<SyntheticTrace> =
        tasks.flatMap { tasks ->
            totals(tasks).flatMap { fragments ->
                taskMinutes.flatMap { minutes ->
                    tasksAtOnce.flatMap { atOnce ->
                        cores.flatMap { cores ->
                            steady.flatMap { steady ->
                                staggered.flatMap { staggered ->
                                    gpu.flatMap { gpu ->
                                        efficient.map { efficient ->
                                            SyntheticTrace(
                                                entry, tasks, fragments, minutes, atOnce, cores, steady, staggered, gpu, efficient,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    /** Every reason these properties make no trace that can be generated, each starting with its property. */
    fun problems(): List<String> {
        val given = listOfNotNull(fragments, fragmentsPerTask)
        if (given.size != 1) {
            return listOf("fragments, fragmentsPerTask: give exactly one of the two")
        }

        val written = lists().flatMap { (key, values) -> listProblems(key, values) }
        if (written.isNotEmpty()) {
            return written
        }

        return tooFewFragments() + tooShortTasks()
    }

    private fun lists(): Map<String, List<Any>> =
        mapOf(
            "tasks" to tasks,
            (if (fragments != null) "fragments" else "fragmentsPerTask") to (fragments ?: fragmentsPerTask.orEmpty()),
            "taskMinutes" to taskMinutes,
            "tasksAtOnce" to tasksAtOnce,
            "cores" to cores,
            "steady" to steady,
            "staggered" to staggered,
            "gpu" to gpu,
            "efficient" to efficient,
        )

    private fun totals(tasks: Int): List<Long> = fragments ?: fragmentsPerTask.orEmpty().map { it.toLong() * tasks }

    private fun tooFewFragments(): List<String> {
        val totals = fragments ?: return emptyList()

        return tasks.flatMap { tasks ->
            totals.filter { it < tasks }.map { "fragments: $it is fewer than the $tasks tasks it is spread over" }
        }
    }

    /** A fragment lasts at least a millisecond, and the most fragments a task has share its time. */
    private fun tooShortTasks(): List<String> {
        val perTask = tasks.flatMap { tasks -> totals(tasks).map { (it + tasks - 1) / tasks } }.distinct()

        return taskMinutes.flatMap { minutes ->
            perTask.filter { it > minutes * MS_PER_MINUTE }.map {
                "taskMinutes: a task of $minutes minute(s) is too short for $it fragments of at least 1 ms each"
            }
        }
    }
}

private fun listProblems(
    key: String,
    values: List<Any>,
): List<String> {
    if (values.isEmpty()) {
        return listOf("$key: must not be empty")
    }

    val repeated = values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.map { "$key: $it is listed more than once" }
    val numbers = values.filterIsInstance<Number>().map { it.toLong() }
    val notPositive = numbers.filter { it <= 0 }.distinct().map { "$key: $it is not greater than zero" }
    val tooWide = numbers.filter { key == "cores" && it > HOST_CORES }.map { "cores: $it is more than the $HOST_CORES cores of a host" }

    return repeated + notPositive + tooWide
}

/**
 * One generated trace. Every task runs for [taskMinutes], in fragments of equal length, and uses
 * [cores] cores. The tasks are submitted evenly so that [tasksAtOnce] of them run at the same time
 * when the hosts are enough.
 *
 * @property steady Whether every fragment of a task has the same usage. Otherwise each fragment's differs from the last.
 * @property staggered Whether each task starts its own number of milliseconds off the fragment grid, so that no two
 *   tasks change their usage at the same moment, as in a trace of jobs. Otherwise all tasks change it together, as in
 *   a trace sampled at a fixed period.
 * @property gpu Whether the trace has GPU columns, with a GPU usage on every fragment.
 * @property efficient Whether OpenDC reads the trace with its efficient loader. The files are the same either way.
 */
data class SyntheticTrace(
    val entry: String,
    val tasks: Int,
    val fragments: Long,
    val taskMinutes: Int = DEFAULT_TASK_MINUTES,
    val tasksAtOnce: Int = DEFAULT_TASKS_AT_ONCE,
    val cores: Int = DEFAULT_CORES,
    val steady: Boolean = false,
    val staggered: Boolean = false,
    val gpu: Boolean = false,
    val efficient: Boolean = false,
) {
    /** The entry, the tasks and the fragments, then each property away from its default. */
    val name: String
        get() = if (efficient) "$filesName-eff" else filesName

    /** The name of the files, which the two loaders share. */
    val filesName: String
        get() =
            buildList {
                add("$entry-t${compact(tasks.toLong())}-f${compact(fragments)}")
                if (taskMinutes != DEFAULT_TASK_MINUTES) add("d${taskMinutes}m")
                if (tasksAtOnce != DEFAULT_TASKS_AT_ONCE) add("a${compact(tasksAtOnce.toLong())}")
                if (cores != DEFAULT_CORES) add("c$cores")
                if (steady) add("steady")
                if (staggered) add("stag")
                if (gpu) add("gpu")
            }.joinToString("-")

    val taskMs: Long
        get() = taskMinutes * MS_PER_MINUTE

    /** The fragments of most tasks; the first `fragments % tasks` tasks have one more. */
    private val fewestFragments: Long
        get() = fragments / tasks

    /** The length of a fragment of most tasks. Submissions fall on multiples of it unless the trace is [staggered]. */
    private val gridMs: Long
        get() = taskMs / fewestFragments

    fun fragmentsOf(task: Int): Int = (fewestFragments + if (task < fragments % tasks) 1 else 0).toInt()

    /** Equal shares of the task's time, the last fragment taking what the division leaves. */
    fun fragmentDurations(task: Int): LongArray {
        val count = fragmentsOf(task)
        val each = taskMs / count

        return LongArray(count) { if (it == count - 1) taskMs - each * (count - 1) else each }
    }

    /** When [task] is submitted, in milliseconds after [START_MS]. Never earlier than the task before it. */
    fun submissionMs(task: Int): Long {
        val even = if (tasksAtOnce >= tasks) 0L else task.toLong() * taskMs / tasksAtOnce

        return if (staggered) even + task else even / gridMs * gridMs
    }

    val shape: TraceShape
        get() = TraceShape(tasks = tasks.toLong(), fragments = fragments, spanSeconds = (submissionMs(tasks - 1) + taskMs) / MS_PER_SECOND)

    /** The time all tasks run for together. */
    val taskSeconds: Double
        get() = tasks * taskMs / MS_PER_SECOND
}

/** A count in a name: `1M` for a million, `10k` for ten thousand, the digits otherwise. */
private fun compact(count: Long): String =
    when {
        count % 1_000_000 == 0L -> "${count / 1_000_000}M"
        count % 1000 == 0L -> "${count / 1000}k"
        else -> count.toString()
    }
