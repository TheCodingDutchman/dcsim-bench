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
import org.opendc.sdk.model.checkpoint.CheckpointModelSpec
import org.opendc.sdk.model.failure.FailurePrefabSpec
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.failure.PrefabFailureSpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.scheduler.SchedulerPrefabSpec

/** The shipped model is a frozen baseline, so its figures for bitbrains-small must never move. */
class ShippedPredictionTest {
    private val bitbrainsSmall = TraceShape(tasks = 50, fragments = 276_979, spanSeconds = 600.0)

    private val g5k = GridFailure("g5k", PrefabFailureSpec(FailurePrefabSpec.G5k06Exp))
    private val hourly = GridCheckpoint("hourly", CheckpointModelSpec())

    private val point =
        GridPoint(
            workload = PointWorkload(name = "bitbrains-small", path = "bitbrains-small", efficient = false),
            hosts = 8,
            allocationPolicy = GridPolicy("mem", PrefabAllocationPolicySpec()),
            failureModel = GridFailure("nofail", NoFailureSpec),
            checkpointModel = GridCheckpoint("nockpt"),
            exportIntervalMinutes = 5,
            tables = TableSet.ALL,
            sampleFraction = 1.0,
            seed = 0,
            collector = Collector.DEFAULT,
            maxHeapMb = 1024,
            reference = true,
        )

    @Test
    fun `a plain point keeps its heap and seconds`() {
        val predicted = shippedPrediction(point, bitbrainsSmall)

        assertEquals(102.52332, predicted.peakMemoryMb, DELTA)
        assertEquals(2.980162848, predicted.cpuSeconds, DELTA)
    }

    @Test
    fun `a shorter interval costs more, and without the host table exporting costs nothing`() {
        assertEquals(3.43864944, shippedPrediction(point.copy(exportIntervalMinutes = 1), bitbrainsSmall).cpuSeconds, DELTA)
        assertEquals(2.8655412, shippedPrediction(point.copy(tables = TableSet.NONE), bitbrainsSmall).cpuSeconds, DELTA)
    }

    @Test
    fun `failures add a quarter to the seconds, checkpoints fifteen percent, and neither moves the heap`() {
        val failing = shippedPrediction(point.copy(failureModel = g5k), bitbrainsSmall)
        val checkpointing = shippedPrediction(point.copy(checkpointModel = hourly), bitbrainsSmall)
        val both = shippedPrediction(point.copy(failureModel = g5k, checkpointModel = hourly), bitbrainsSmall)

        assertEquals(3.72520356, failing.cpuSeconds, DELTA)
        assertEquals(3.4271872752, checkpointing.cpuSeconds, DELTA)
        assertEquals(4.1722279872, both.cpuSeconds, DELTA)

        val heap = shippedPrediction(point, bitbrainsSmall).peakMemoryMb
        assertEquals(listOf(heap, heap, heap), listOf(failing, checkpointing, both).map { it.peakMemoryMb })
    }

    @Test
    fun `sampling lowers the seconds but not the heap, since the whole trace is loaded first`() {
        val whole = shippedPrediction(point, bitbrainsSmall)
        val sampled = shippedPrediction(point.copy(sampleFraction = 0.1), bitbrainsSmall)

        assertTrue(sampled.cpuSeconds < whole.cpuSeconds, "$sampled against $whole")
        assertEquals(whole.peakMemoryMb, sampled.peakMemoryMb)
    }

    @Test
    fun `the allocation policy, the collector and the heap are not in the model`() {
        val coreMem = GridPolicy("core-mem", PrefabAllocationPolicySpec(SchedulerPrefabSpec.CoreMem))
        val elsewhere = point.copy(allocationPolicy = coreMem, collector = Collector.SERIAL, maxHeapMb = 64)

        assertEquals(shippedPrediction(point, bitbrainsSmall), shippedPrediction(elsewhere, bitbrainsSmall))
    }

    private companion object {
        const val DELTA = 1e-9
    }
}
