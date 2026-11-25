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

package org.opendc.bench.experiments.dispatch

import com.github.ajalt.clikt.testing.test
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.DispatchCommand
import org.opendc.bench.Fixtures
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridWorkload
import org.opendc.bench.synthetic.SyntheticSweep
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class DispatchTest {
    @TempDir
    lateinit var dir: Path

    private val out: Path get() = dir.resolve("out")

    private val grid =
        Grid(
            workloads =
                listOf(
                    GridWorkload(name = "bb", path = "bitbrains-small"),
                    GridWorkload(
                        name = "mix",
                        synthetic = SyntheticSweep(tasks = listOf(10), fragmentsPerTask = listOf(4), efficient = listOf(false, true)),
                        hosts = listOf(4),
                    ),
                ),
            hosts = listOf(8, 16),
            seeds = listOf(0, 1),
            maxHeapMb = listOf(512, 256),
        )

    private fun dispatchTo(
        server: FakeServer,
        token: String? = null,
    ): DispatchRecords =
        dispatch(
            DispatchJob(
                experiments = PlannedExperiment.plan(grid),
                api = OpendcApi(server.url, token?.let { Credentials.Bearer(it) } ?: Credentials.Anonymous),
                project = "stress",
                tracesRoot = Fixtures.TRACES,
                out = out,
                pollInterval = Duration.ofMillis(10),
            ),
        )

    @Test
    fun `every scenario of the grid runs on the server once, and each attempt names its point`() {
        FakeServer().use { dispatchTo(it) }

        val attempts = rows(ATTEMPTS_FILE)
        assertEquals(grid.points().map { it.scenarioId }.distinct().sorted(), attempts.map { it.getValue("point") }.sorted())
        assertTrue(attempts.all { it["outcome"] == "succeeded" && it["estimated_peak_memory_mb"] == "100.0" })
        assertEquals(listOf("succeeded", "succeeded"), rows(EXPERIMENTS_FILE).map { it["state"] })
    }

    @Test
    fun `each execution is written with its grant and the start a look at the platform saw`() {
        FakeServer().use { dispatchTo(it) }

        val executions = rows(EXECUTIONS_FILE)
        assertEquals(listOf("bb seeds 0-1", "mix seeds 0-1"), executions.map { it.getValue("experiment") }.sorted())
        assertTrue(executions.all { it.getValue("started_at").isNotEmpty() && it["reason"] == "ok" })
        assertTrue(rows(CAPACITY_FILE).isNotEmpty())
    }

    @Test
    fun `each trace is uploaded once, and both loaders of a synthetic trace read the same upload`() {
        val uploaded = FakeServer().use { server -> dispatchTo(server).let { server.uploaded } }

        assertEquals(2, uploaded.size)
        assertTrue(uploaded.any { it.startsWith("me/bitbrains-small-") } && uploaded.any { it.startsWith("me/mix-t10-f40-") })
    }

    @Test
    fun `a dispatch run again follows what the project holds and sends nothing again`() {
        FakeServer().use { server ->
            val first = dispatchTo(server)
            val again = dispatchTo(server)

            assertEquals(2, server.created)
            assertEquals(2, server.uploaded.size)
            assertEquals(first.attempts.map { it.point.scenarioId to it.attempt }, again.attempts.map { it.point.scenarioId to it.attempt })
        }
    }

    @Test
    fun `a refused experiment is written down with the server's reasons, and the others run`() {
        FakeServer(refuses = setOf("bb seeds 0-1")).use { server ->
            dispatchTo(server)
            assertEquals(listOf("mix seeds 0-1"), server.held)
        }

        val refused = rows(EXPERIMENTS_FILE).single { it["experiment"] == "bb seeds 0-1" }
        assertEquals("refused", refused["state"])
        assertTrue("Scenario 0 needs about 99999 MB" in refused.getValue("note"), refused["note"])
        assertTrue(rows(ATTEMPTS_FILE).all { it["experiment"] == "mix seeds 0-1" })
    }

    @Test
    fun `every retry is an attempt of its own, with the estimate it was packed by`() {
        FakeServer(outOfMemoryAttempts = 1).use { dispatchTo(it) }

        val run = rows(ATTEMPTS_FILE).filter { it["point"] == "bb-h8-mem-nofail-nockpt-i5m-all-s1.0-seed0" }
        assertEquals(listOf("1", "2"), run.map { it["attempt"] })
        assertEquals(listOf("oom", ""), run.map { it["reason"] })
        assertEquals("ran out of heap, at 64 MB", run.first()["message"])
        assertEquals(listOf("100.0", "200.0"), run.map { it["estimated_peak_memory_mb"] })
    }

    @Test
    fun `a token reaches the server, but not the signed URLs that uploads in parts go to`() {
        FakeServer(token = "odc_pat_secret", signedUploads = true).use { server ->
            dispatchTo(server, token = "odc_pat_secret")
            assertEquals(2, server.uploaded.size)
        }

        assertTrue(rows(ATTEMPTS_FILE).all { it["outcome"] == "succeeded" })
    }

    @Test
    fun `an account that is no administrator records neither executions nor capacity`() {
        FakeServer(administrator = false).use { dispatchTo(it) }

        assertFalse(Files.exists(out.resolve(EXECUTIONS_FILE)))
        assertFalse(Files.exists(out.resolve(CAPACITY_FILE)))
        assertTrue(rows(ATTEMPTS_FILE).all { it["outcome"] == "succeeded" && it["estimated_peak_memory_mb"] == "" })
    }

    @Test
    fun `a dry run lists the experiments and contacts nobody`() {
        val result = command("--api-url", "http://127.0.0.1:1", "--dry-run")

        assertEquals(0, result.statusCode, result.output)
        assertEquals(
            listOf("bb seeds 0-1: 4 runs of 1 trace(s)", "mix seeds 0-1: 4 runs of 2 trace(s)", "2 experiment(s) with 8 runs"),
            result.stdout.lines().filter { it.isNotBlank() },
        )
    }

    @Test
    fun `a server that cannot be reached ends the command in plain words`() {
        val result = command("--api-url", "http://127.0.0.1:1")

        assertEquals(1, result.statusCode)
        assertTrue("The server at http://127.0.0.1:1 could not be reached" in result.stderr, result.stderr)
    }

    private fun command(vararg more: String) =
        DispatchCommand().test(
            "--grid",
            Files.writeString(dir.resolve("grid.json"), Json.encodeToString(Grid.serializer(), grid)).toString(),
            "--traces",
            Fixtures.TRACES.toString(),
            "--project",
            "stress",
            "--out",
            out.toString(),
            *more,
        )

    private fun rows(file: String): List<Map<String, String>> {
        val lines = Files.readAllLines(out.resolve(file))
        val header = cellsOf(lines.first())
        return lines.drop(1).map { header.zip(cellsOf(it)).toMap() }
    }

    private fun cellsOf(line: String): List<String> {
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var index = 0

        while (index < line.length) {
            val char = line[index]
            when {
                quoted && char == '"' && line.getOrNull(index + 1) == '"' -> {
                    cell.append('"')
                    index += 1
                }
                char == '"' -> quoted = !quoted
                char == ',' && !quoted -> {
                    cells += cell.toString()
                    cell.clear()
                }
                else -> cell.append(char)
            }
            index += 1
        }

        cells += cell.toString()
        return cells
    }
}
