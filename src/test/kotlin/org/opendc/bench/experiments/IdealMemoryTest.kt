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

package org.opendc.bench.experiments

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.Fixtures
import org.opendc.bench.MeasureJob
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridWorkload
import org.opendc.bench.grid.TableSet
import org.opendc.bench.launch.RunSettings
import org.opendc.bench.launch.StubRun
import org.opendc.bench.report.SIMULATOR_FILE
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class IdealMemoryTest {
    @TempDir
    lateinit var dir: Path

    private val grid =
        Grid(
            workloads = listOf(GridWorkload(name = "bb", path = "bitbrains-small")),
            hosts = listOf(8),
            tables = listOf(TableSet.NONE),
            maxHeapMb = listOf(4096),
        )

    @Test
    fun `a search closes the bounds of the smallest heap to within its tolerance`() {
        searchIdealMemory(job(), increaseAfterFound = false, toleranceMb = 8)

        val runs = heapAndExitReasonOfEachRun()
        val finished = runs.filter { it.second == "OK" }.minOf { it.first }
        val failed = runs.filter { it.second == "OOM" && it.first < finished }.maxOf { it.first }

        assertTrue(finished - failed < 8, "the search stopped at $failed and $finished: $runs")
    }

    @Test
    fun `a search marks its output directory with its simulator`() {
        searchIdealMemory(job(), increaseAfterFound = false, toleranceMb = 8)

        assertEquals("OPENDC3", Files.readString(dir.resolve("out").resolve(SIMULATOR_FILE)))
    }

    @Test
    fun `the rise after a search takes steps of a twentieth of the minimum, and at least 1 MiB`() {
        assertEquals((105..155 step 5).toList(), heapsAfterSearch(100))
        assertEquals((11..16).toList(), heapsAfterSearch(10))
    }

    private fun job() =
        MeasureJob(
            grid = grid,
            tracesRoot = Fixtures.TRACES,
            out = dir.resolve("out"),
            settings = RunSettings(timeout = Duration.ofSeconds(30), histogram = false),
            runMain = StubRun::class.java.name,
        )

    private fun heapAndExitReasonOfEachRun(): List<Pair<Int, String>> {
        val lines = Files.readAllLines(dir.resolve("out/measurements.csv"))
        val header = lines.first().split(',')

        return lines.drop(1).map { line ->
            val cells = header.zip(line.split(',')).toMap()
            cells.getValue("heap_mb").toInt() to cells.getValue("exit_reason")
        }
    }
}
