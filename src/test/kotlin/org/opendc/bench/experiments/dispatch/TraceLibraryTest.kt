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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class TraceLibraryTest {
    @TempDir
    lateinit var dir: Path

    private val acceptedByServer = Regex("[a-z0-9][a-z0-9._-]{0,99}")

    private fun files(
        name: String,
        tasks: String,
    ): List<Path> {
        val trace = Files.createDirectories(dir.resolve(name))
        return listOf(Files.writeString(trace.resolve("tasks.parquet"), tasks), Files.writeString(trace.resolve("fragments.parquet"), "f"))
    }

    @Test
    fun `a name is the key in the characters a library allows, then a digest of the files`() {
        val name = TraceLibrary.nameOf("_Borg Day (v2)", files("a", "t"))

        assertTrue(name.matches(Regex("borg-day-v2-[0-9a-f]{12}")), name)
    }

    @Test
    fun `the same files make the same name wherever they are, and changed files another`() {
        val first = TraceLibrary.nameOf("trace", files("a", "t"))

        assertEquals(first, TraceLibrary.nameOf("trace", files("b", "t")))
        assertNotEquals(first, TraceLibrary.nameOf("trace", files("c", "changed")))
    }

    @Test
    fun `a long key is cut so that the name fits, and a key of no usable characters leaves the digest`() {
        val long = TraceLibrary.nameOf("x".repeat(300), files("a", "t"))
        val bare = TraceLibrary.nameOf("___", files("b", "t"))

        assertEquals(100, long.length)
        assertTrue(long.matches(acceptedByServer) && bare.matches(acceptedByServer), "$long $bare")
        assertEquals(12, bare.length)
    }
}
