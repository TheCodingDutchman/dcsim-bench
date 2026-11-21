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

package org.opendc.bench.grid

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.opendc.bench.trace.TraceShape

/** The shipped model is a frozen baseline, so its figures for bitbrains-small must never move. */
class ShippedPredictionTest {
    private val bitbrainsSmall = TraceShape(tasks = 50, fragments = 276_979, spanSeconds = 600.0)

    private fun point(
        interval: Int = 5,
        tables: TableSet = TableSet.ALL,
        sample: Double = 1.0,
    ) = GridPoint(
        trace = GridTrace(name = "bitbrains-small", path = "bitbrains-small", hosts = listOf(8)),
        hosts = 8,
        exportIntervalMinutes = interval,
        tables = tables,
        sampleFraction = sample,
        collector = Collector.DEFAULT,
        heap = HeapChoice.Measure(1024),
    )

    @Test
    fun `the base point keeps its heap and seconds`() {
        val predicted = shippedPrediction(point(), bitbrainsSmall)

        assertEquals(102.52332, predicted.peakMemoryMb, DELTA)
        assertEquals(2.980162848, predicted.cpuSeconds, DELTA)
    }

    @Test
    fun `a shorter interval costs more, and without the host table exporting costs nothing`() {
        assertEquals(3.43864944, shippedPrediction(point(interval = 1), bitbrainsSmall).cpuSeconds, DELTA)
        assertEquals(2.8655412, shippedPrediction(point(tables = TableSet.NONE), bitbrainsSmall).cpuSeconds, DELTA)
    }

    @Test
    fun `a heap factor scales the predicted peak`() {
        assertEquals(206, heapMb(HeapChoice.Factor(2.0), shippedPrediction(point(), bitbrainsSmall).peakMemoryMb))
    }

    @Test
    fun `sampling lowers the seconds but not the heap, since the whole trace is loaded first`() {
        val whole = shippedPrediction(point(), bitbrainsSmall)
        val sampled = shippedPrediction(point(sample = 0.1), bitbrainsSmall)

        assertTrue(sampled.cpuSeconds < whole.cpuSeconds, "$sampled against $whole")
        assertEquals(whole.peakMemoryMb, sampled.peakMemoryMb)
    }

    private companion object {
        const val DELTA = 1e-9
    }
}
