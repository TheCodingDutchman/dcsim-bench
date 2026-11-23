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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opendc.bench.trace.TraceShape

/**
 * A synthetic trace is found again by its name alone, so the name has to say everything that sets
 * its contents, and the contents have to follow from the properties the way the guide says.
 */
class SyntheticTraceTest {
    private val hour = 3_600_000L

    private fun assertProblem(
        sweep: SyntheticSweep,
        vararg parts: String,
    ) {
        val problems = sweep.problems()
        assertTrue(problems.any { problem -> parts.all { it in problem } }, "no problem names ${parts.toList()}: $problems")
    }

    @Test
    fun `a sweep stands for one trace per combination, the first property slowest`() {
        val sweep = SyntheticSweep(tasks = listOf(10, 100), fragments = listOf(1000), efficient = listOf(false, true))

        val names = sweep.traces("plane").map { it.name }

        assertEquals(listOf("plane-t10-f1k", "plane-t10-f1k-eff", "plane-t100-f1k", "plane-t100-f1k-eff"), names)
    }

    @Test
    fun `a sweep counts its traces without building them`() {
        val sweep = SyntheticSweep(tasks = (1..1000).toList(), fragments = (1000L..2000L).toList(), cores = (1..16).toList())

        assertEquals(1000L * 1001 * 16, sweep.count())
        assertEquals(4L, SyntheticSweep(tasks = listOf(1, 2), fragmentsPerTask = listOf(1, 2)).count())
    }

    @Test
    fun `a name lists the tasks and fragments, and every other property away from its default`() {
        val plain = SyntheticTrace(entry = "plane", tasks = 100, fragments = 1_000_000)
        val everything =
            SyntheticTrace(
                entry = "plane",
                tasks = 2_000_000,
                fragments = 60_000_000,
                taskMinutes = 6,
                tasksAtOnce = 10_000,
                cores = 16,
                steady = true,
                staggered = true,
                gpu = true,
                efficient = true,
            )

        assertEquals("plane-t100-f1M", plain.name)
        assertEquals("plane-t2M-f60M-d6m-a10k-c16-steady-stag-gpu-eff", everything.name)
        assertEquals("plane-t2M-f60M-d6m-a10k-c16-steady-stag-gpu", everything.filesName, "both loaders read the same files")
        assertEquals("plane-t1021-f1531k", SyntheticTrace(entry = "plane", tasks = 1021, fragments = 1_531_000).name)
    }

    @Test
    fun `fragments per task are the fragments of every task`() {
        val traces = SyntheticSweep(tasks = listOf(10), fragmentsPerTask = listOf(3)).traces("x")

        assertEquals(30L, traces.single().fragments)
        assertEquals("x-t10-f30", traces.single().name)
    }

    @Test
    fun `the fragments are spread evenly over the tasks, and the first tasks take what is left`() {
        val trace = SyntheticTrace(entry = "x", tasks = 3, fragments = 10)

        assertEquals(listOf(4, 3, 3), (0 until 3).map { trace.fragmentsOf(it) })
    }

    @Test
    fun `the fragments of a task share its time, and the last takes what is left`() {
        val trace = SyntheticTrace(entry = "x", tasks = 1, fragments = 7, taskMinutes = 1)

        val durations = trace.fragmentDurations(0)

        assertEquals(List(6) { 8571L } + 8574L, durations.toList())
        assertEquals(60_000L, durations.sum())
    }

    @Test
    fun `tasks at once spaces the submissions evenly, on the grid of the fragments`() {
        // Tasks of an hour in four fragments of 15 minutes, three at once: one every 20 minutes, moved back onto the grid
        val trace = SyntheticTrace(entry = "x", tasks = 7, fragments = 28, tasksAtOnce = 3)

        val minutes = (0 until 7).map { trace.submissionMs(it) / 60_000 }

        assertEquals(listOf(0L, 15, 30, 60, 75, 90, 120), minutes)
    }

    @Test
    fun `as many tasks at once as there are tasks submits them all at the start`() {
        val trace = SyntheticTrace(entry = "x", tasks = 5, fragments = 5, tasksAtOnce = 5)

        assertEquals(List(5) { 0L }, (0 until 5).map { trace.submissionMs(it) })
    }

    @Test
    fun `a staggered task starts its own number of milliseconds off the spacing, in the order of the tasks`() {
        val trace = SyntheticTrace(entry = "x", tasks = 7, fragments = 28, tasksAtOnce = 3, staggered = true)

        val submissions = (0 until 7).map { trace.submissionMs(it) }

        assertEquals((0 until 7).map { it * 20 * 60_000L + it }, submissions)
    }

    @Test
    fun `the shape counts the rows and spans from the first submission to the end of the last task`() {
        val trace = SyntheticTrace(entry = "x", tasks = 7, fragments = 28, tasksAtOnce = 3)

        assertEquals(TraceShape(tasks = 7, fragments = 28, spanSeconds = (120 * 60_000L + hour) / 1000.0), trace.shape)
        assertEquals(7 * 3600.0, trace.taskSeconds)
    }

    @Test
    fun `a sound sweep has no problems`() {
        val sweep = SyntheticSweep(tasks = listOf(10, 100), fragments = listOf(100, 1000), cores = listOf(1, 16), gpu = listOf(false, true))

        assertEquals(emptyList<String>(), sweep.problems())
    }

    @Test
    fun `a sweep gives its fragments either in all or per task`() {
        assertProblem(SyntheticSweep(tasks = listOf(10)), "fragments", "fragmentsPerTask")
        val both = SyntheticSweep(tasks = listOf(10), fragments = listOf(10), fragmentsPerTask = listOf(1))

        assertProblem(both, "fragments", "fragmentsPerTask")
    }

    @Test
    fun `no property may be empty or list a value twice`() {
        assertProblem(SyntheticSweep(tasks = emptyList(), fragmentsPerTask = listOf(1)), "tasks", "must not be empty")
        assertProblem(SyntheticSweep(tasks = listOf(10), fragmentsPerTask = listOf(1), gpu = emptyList()), "gpu", "must not be empty")
        assertProblem(SyntheticSweep(tasks = listOf(10, 10), fragmentsPerTask = listOf(1)), "tasks", "10", "more than once")
        assertProblem(SyntheticSweep(tasks = listOf(10), fragmentsPerTask = listOf(1), steady = listOf(true, true)), "steady", "true")
    }

    @Test
    fun `counts and times are greater than zero, and a task fits the cores of a host`() {
        assertProblem(SyntheticSweep(tasks = listOf(0), fragmentsPerTask = listOf(1)), "tasks", "0")
        assertProblem(SyntheticSweep(tasks = listOf(1), fragmentsPerTask = listOf(0)), "fragmentsPerTask", "0")
        assertProblem(SyntheticSweep(tasks = listOf(1), fragmentsPerTask = listOf(1), taskMinutes = listOf(-5)), "taskMinutes", "-5")
        assertProblem(SyntheticSweep(tasks = listOf(1), fragmentsPerTask = listOf(1), tasksAtOnce = listOf(0)), "tasksAtOnce", "0")
        assertProblem(SyntheticSweep(tasks = listOf(1), fragmentsPerTask = listOf(1), cores = listOf(0)), "cores", "0")
        assertProblem(SyntheticSweep(tasks = listOf(1), fragmentsPerTask = listOf(1), cores = listOf(17)), "cores", "17", "16")
    }

    @Test
    fun `every task has a fragment, and every fragment lasts a millisecond`() {
        assertProblem(SyntheticSweep(tasks = listOf(10, 100), fragments = listOf(50)), "fragments", "50", "100 tasks")
        assertProblem(SyntheticSweep(tasks = listOf(1), fragmentsPerTask = listOf(70_000), taskMinutes = listOf(1)), "70000", "1 minute")
    }
}
