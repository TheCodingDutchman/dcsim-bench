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

package org.opendc.bench.run

import kotlinx.serialization.json.Json
import mu.KotlinLogging
import java.io.IOException
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines

private val logger = KotlinLogging.logger {}

private const val KB_PER_MB = 1024.0
private const val BYTES_PER_MB = 1024.0 * 1024.0

private val WHITESPACE = Regex("\\s+")

public fun writePeakMemory(file: Path) {
    try {
        Files.writeString(file, Json.encodeToString(PeakMemory.serializer(), peakMemory()))
    } catch (e: IOException) {
        logger.warn { "Could not write the peak memory report: ${e.message}" }
    }
}

public fun peakMemory(): PeakMemory {
    val status = Path.of("/proc/self/status")
    if (!status.exists()) {
        return PeakMemory.Unmeasured
    }

    val residentKb =
        status.readLines().firstOrNull { it.startsWith("VmHWM:") }?.split(WHITESPACE)?.getOrNull(1)?.toDoubleOrNull()
            ?: return PeakMemory.Unmeasured
    val liveHeap =
        ManagementFactory
            .getMemoryPoolMXBeans()
            .filter { it.type == MemoryType.HEAP }
            .sumOf { it.peakUsage?.used ?: 0L }

    return PeakMemory.Measured(residentMb = residentKb / KB_PER_MB, liveHeapMb = liveHeap / BYTES_PER_MB)
}
