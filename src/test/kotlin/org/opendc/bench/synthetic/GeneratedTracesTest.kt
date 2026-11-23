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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.grid.PointWorkload
import java.nio.file.Files
import java.nio.file.Path

/** A node's disk holds one generated trace at a time, and nothing once the command ends. */
class GeneratedTracesTest {
    @TempDir
    lateinit var dir: Path

    private val stored = PointWorkload(name = "surf", path = "traces/surf", efficient = false)

    private fun member(trace: SyntheticTrace) =
        PointWorkload(name = trace.name, path = trace.filesName, efficient = trace.efficient, synthetic = trace)

    private val small = SyntheticTrace(entry = "small", tasks = 4, fragments = 8)

    @Test
    fun `a stored trace is read where the traces are`() {
        GeneratedTraces(dir.resolve("generated"), dir.resolve("traces")).use { traces ->
            assertEquals(dir.resolve("traces"), traces.rootFor(stored))
            assertFalse(Files.exists(dir.resolve("generated")), "nothing is generated for it")
        }
    }

    @Test
    fun `a synthetic trace is generated on first use, under the root its point reads from`() {
        GeneratedTraces(dir.resolve("generated"), dir.resolve("traces")).use { traces ->
            val root = traces.rootFor(member(small))

            assertTrue(Files.isRegularFile(root.resolve(small.filesName).resolve("tasks.parquet")))
            assertTrue(Files.isRegularFile(root.resolve(small.filesName).resolve("fragments.parquet")))
        }
    }

    @Test
    fun `the loaders of one trace share its files, and another trace replaces them`() {
        GeneratedTraces(dir.resolve("generated"), dir.resolve("traces")).use { traces ->
            val root = traces.rootFor(member(small))
            val files = root.resolve(small.filesName).resolve("fragments.parquet")
            val written = Files.getLastModifiedTime(files)

            traces.rootFor(member(small.copy(efficient = true)))
            assertEquals(written, Files.getLastModifiedTime(files), "the efficient loader reads the same files")

            val other = small.copy(tasks = 2)
            traces.rootFor(member(other))
            assertFalse(Files.exists(root.resolve(small.filesName)), "one trace at a time")
            assertTrue(Files.exists(root.resolve(other.filesName)))
        }
    }

    @Test
    fun `nothing is left once the command ends`() {
        val root = dir.resolve("generated")

        GeneratedTraces(root, dir.resolve("traces")).use { it.rootFor(member(small)) }

        assertFalse(Files.exists(root))
    }
}
