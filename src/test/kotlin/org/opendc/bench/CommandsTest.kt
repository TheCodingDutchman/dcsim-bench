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

package org.opendc.bench

import com.github.ajalt.clikt.testing.CliktCommandTestResult
import com.github.ajalt.clikt.testing.test
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridWorkload
import org.opendc.bench.grid.TableSet
import java.nio.file.Files
import java.nio.file.Path

/**
 * The plan is read by a person before a campaign and by the DAS-5 job script during one, so its
 * lines keep their shape. A grid or a point name that cannot run says why in words, for `plan` and
 * for `measure`, instead of a stack trace.
 */
class CommandsTest {
    @TempDir
    lateinit var dir: Path

    private val grid =
        Grid(
            workloads =
                listOf(
                    GridWorkload(name = "bb", path = "bitbrains-small"),
                    GridWorkload(name = "bb-starved", path = "bitbrains-small", hosts = listOf(1)),
                ),
            hosts = listOf(8, 16),
            tables = listOf(TableSet.ALL, TableSet.NONE),
            maxHeapMb = listOf(512, 256, 128),
        )

    private val unusable = grid.copy(tables = emptyList(), maxHeapMb = listOf(0))

    private fun file(grid: Grid): String = file(Json.encodeToString(Grid.serializer(), grid))

    private fun file(text: String): String = Files.writeString(dir.resolve("grid.json"), text).toString()

    private fun plan(
        gridFile: String,
        traces: Path = Fixtures.TRACES,
    ): CliktCommandTestResult = PlanCommand().test("--grid", gridFile, "--traces", traces.toString())

    private fun measure(
        gridFile: String,
        vararg more: String,
    ): CliktCommandTestResult =
        MeasureCommand().test("--grid", gridFile, "--traces", Fixtures.TRACES.toString(), "--out", dir.resolve("out").toString(), *more)

    private fun assertNothingMeasured() = assertFalse(Files.exists(dir.resolve("out")), "nothing may run")

    @Test
    fun `the lines the job script picks a point from are the points, in the order of the grid`() {
        val result = plan(file(grid))

        assertEquals(0, result.statusCode, result.output)
        val picked = result.stdout.lines().filter { " heap " in it }.map { it.substringBefore(" ") }
        assertEquals(grid.points().map { it.id }, picked)
    }

    @Test
    fun `a workload is described once, and a point by its heap and what the shipped model says`() {
        val lines = plan(file(grid)).stdout.lines()

        assertTrue(lines[0].matches(Regex("bb: 50 tasks, 276979 fragments, \\d+ s of simulated time")), lines[0])
        assertTrue(lines[1].startsWith("bb-starved: 50 tasks, "), lines[1])
        assertEquals("bb-h8-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x512m  heap 512 MB  shipped model says 3 s and 103 MB", lines[2])
    }

    @Test
    fun `the plan ends with the product spelled out and the number of points`() {
        val lines = plan(file(grid)).stdout.trimEnd().lines()

        assertEquals("3 workload-host pairs x 2 tables x 3 maxHeapMb", lines[lines.size - 2])
        assertEquals("18 points, 1 repeat(s) each", lines.last())
    }

    @Test
    fun `one workload on one host count is one pair, and an axis with one value is not named`() {
        val single =
            Grid(workloads = listOf(GridWorkload(name = "bb", path = "bitbrains-small")), hosts = listOf(8), maxHeapMb = listOf(512))

        val lines = plan(file(single)).stdout.trimEnd().lines()

        assertEquals("1 workload-host pair", lines[lines.size - 2])
        assertEquals("1 points, 1 repeat(s) each", lines.last())
    }

    @Test
    fun `the shipped grid plans as 48 points`() {
        val result = plan("src/main/resources/grids/public.json", traces = Path.of(""))

        val lines = result.stdout.trimEnd().lines()
        assertEquals(48, lines.count { " heap " in it }, result.output)
        assertEquals("8 workload-host pairs x 2 tables x 3 maxHeapMb", lines[lines.size - 2])
        assertEquals("48 points, 1 repeat(s) each", lines.last())
    }

    @Test
    fun `a grid that cannot be used ends the plan with every problem and no stack trace`() {
        val result = plan(file(unusable))

        assertEquals(1, result.statusCode)
        assertEquals("", result.stdout)
        assertTrue("tables: must not be empty" in result.stderr, result.stderr)
        assertTrue(result.stderr.lines().any { it.trim().startsWith("maxHeapMb: 0") }, result.stderr)
        assertFalse("Exception" in result.stderr, result.stderr)
    }

    @Test
    fun `a grid that cannot be used ends a measurement with every problem before anything runs`() {
        val result = measure(file(unusable))

        assertEquals(1, result.statusCode)
        assertTrue("tables: must not be empty" in result.stderr, result.stderr)
        assertTrue(result.stderr.lines().any { it.trim().startsWith("maxHeapMb: 0") }, result.stderr)
        assertNothingMeasured()
    }

    @Test
    fun `a file that is not a grid ends the plan with the reason`() {
        val result = plan(file("""{ "traces": [] }"""))

        assertEquals(1, result.statusCode)
        assertTrue("traces" in result.stderr, result.stderr)
        assertFalse("Exception" in result.stderr, result.stderr)
    }

    @Test
    fun `measuring only a name the grid does not have is an error that names it`() {
        val known = grid.points().first().id
        val old = "bb-h8-i5m-all-s1.0-default-measure"

        val result = measure(file(grid), "--only", "$known,$old,nowhere")

        assertEquals(1, result.statusCode)
        assertTrue(old in result.stderr && "nowhere" in result.stderr, result.stderr)
        assertFalse(known in result.stderr, result.stderr)
        assertNothingMeasured()
    }
}
