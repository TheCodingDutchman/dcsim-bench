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

package org.opendc.bench.opendc2

import org.apache.parquet.example.data.Group
import org.apache.parquet.hadoop.example.GroupReadSupport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.Fixtures
import org.opendc.sdk.model.resource.NamedReference
import org.opendc.sdk.model.resource.UriReference
import org.opendc.sdk.model.workload.EfficientTraceWorkloadSpec
import org.opendc.sdk.model.workload.InlineWorkloadSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import org.opendc.trace.parquet.LocalParquetReader
import java.nio.file.Files
import java.nio.file.Path

class Opendc2TraceTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `the copy holds the memory of each task in kB and every other value as it was`() {
        writeOpendc2Trace(TraceWorkloadSpec(UriReference("bitbrains-small")), Fixtures.TRACES, dir.resolve("trace"))

        val stored = tasksIn(Fixtures.BITBRAINS_SMALL)
        val copied = tasksIn(dir.resolve("trace"))
        assertEquals(50, copied.size)
        assertEquals(stored.map { it.getLong("mem_capacity", 0) * 1000 }, copied.map { it.getLong("mem_capacity", 0) })
        for (column in listOf("id", "submission_time", "duration", "cpu_count", "cpu_capacity")) {
            assertEquals(
                stored.map {
                    it.getValueToString(it.type.getFieldIndex(column), 0)
                },
                copied.map { it.getValueToString(it.type.getFieldIndex(column), 0) },
                column,
            )
        }
    }

    @Test
    fun `a column that only some traces have is kept`() {
        writeOpendc2Trace(EfficientTraceWorkloadSpec(UriReference("solvinity_small_efficient")), Fixtures.TRACES, dir.resolve("trace"))

        val stored = tasksIn(Fixtures.TRACES.resolve("solvinity_small_efficient"))
        val copied = tasksIn(dir.resolve("trace"))
        assertEquals(stored.first().type, copied.first().type)
        assertEquals(stored.map { it.getInteger("num_fragments", 0) }, copied.map { it.getInteger("num_fragments", 0) })
    }

    @Test
    fun `the fragments are the stored file, not a copy of it`() {
        writeOpendc2Trace(TraceWorkloadSpec(UriReference("bitbrains-small")), Fixtures.TRACES, dir.resolve("trace"))

        val fragments = dir.resolve("trace/fragments.parquet")
        assertTrue(Files.isSymbolicLink(fragments))
        assertTrue(Files.isSameFile(Fixtures.BITBRAINS_SMALL.resolve("fragments.parquet"), fragments))
    }

    @Test
    fun `fragments that are a directory get no link, since removing the link would remove them`() {
        val stored = Files.createDirectories(dir.resolve("traces/parts"))
        Files.copy(Fixtures.BITBRAINS_SMALL.resolve("tasks.parquet"), stored.resolve("tasks.parquet"))
        val part = Files.createDirectories(stored.resolve("fragments.parquet")).resolve("part-0.parquet")
        Files.copy(Fixtures.BITBRAINS_SMALL.resolve("fragments.parquet"), part)

        assertThrows(IllegalArgumentException::class.java) {
            writeOpendc2Trace(TraceWorkloadSpec(UriReference("parts")), dir.resolve("traces"), dir.resolve("trace"))
        }

        dir.resolve("trace").toFile().deleteRecursively()
        assertTrue(Files.isRegularFile(part))
    }

    @Test
    fun `a workload that is not a trace in a directory has no copy`() {
        assertThrows(IllegalArgumentException::class.java) { writeOpendc2Trace(InlineWorkloadSpec(emptyList()), Fixtures.TRACES, dir) }
        assertThrows(IllegalArgumentException::class.java) {
            writeOpendc2Trace(TraceWorkloadSpec(NamedReference("bitbrains")), Fixtures.TRACES, dir)
        }
    }

    private fun tasksIn(trace: Path): List<Group> =
        LocalParquetReader(trace.resolve("tasks.parquet"), GroupReadSupport()).use { reader ->
            generateSequence { reader.read() }.toList()
        }
}
