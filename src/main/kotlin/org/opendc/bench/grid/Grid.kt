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

import kotlinx.serialization.Serializable
import org.opendc.sdk.model.telemetry.OutputFileSpec
import kotlin.math.ceil

/** The SDK's default export interval, which every base point runs at. */
const val BASE_INTERVAL_MINUTES = 5

/** The smallest heap a run is started with, whatever a prediction says. */
const val MIN_HEAP_MB = 64

/**
 * What to measure: the traces, each with the host counts to try, and the settings varied one at a
 * time around each trace's base point.
 *
 * @property measureHeapMb The heap a point runs under when it is there to measure need, not to test a grant.
 * @property pointTimeoutMinutes How long one run may take before it is killed and recorded as such.
 */
@Serializable
data class Grid(
    val traces: List<GridTrace>,
    val exportIntervalMinutes: List<Int> = listOf(1, 5, 30),
    val tables: List<TableSet> = listOf(TableSet.HOST_ONLY, TableSet.NONE),
    val sampleFractions: List<Double> = listOf(0.5, 0.1),
    val collectors: List<Collector> = listOf(Collector.SERIAL, Collector.G1),
    val heapFactors: List<Double> = listOf(1.0, 1.5, 2.0),
    val measureHeapMb: Int = 16384,
    val pointTimeoutMinutes: Int = 30,
    val repeats: Int = 1,
) {
    /**
     * Every point of the grid: per trace its base point, then each setting varied alone around it,
     * in the order hosts, interval, tables, sample fraction, collector, heap factor. A setting that
     * equals the base's collapses into it.
     */
    fun points(): List<GridPoint> = traces.flatMap { pointsAround(basePoint(it)) }.distinctBy { it.id }

    private fun basePoint(trace: GridTrace): GridPoint =
        GridPoint(
            trace = trace,
            hosts = trace.hosts.first(),
            exportIntervalMinutes = BASE_INTERVAL_MINUTES,
            tables = TableSet.ALL,
            sampleFraction = 1.0,
            collector = Collector.DEFAULT,
            heap = HeapChoice.Measure(measureHeapMb),
        )

    private fun pointsAround(base: GridPoint): List<GridPoint> =
        listOf(base) +
            base.trace.hosts.map { base.copy(hosts = it) } +
            exportIntervalMinutes.map { base.copy(exportIntervalMinutes = it) } +
            tables.map { base.copy(tables = it) } +
            sampleFractions.map { base.copy(sampleFraction = it) } +
            collectors.map { base.copy(collector = it) } +
            heapFactors.map { base.copy(heap = HeapChoice.Factor(it)) }
}

/**
 * A trace directory holding `tasks.parquet` and `fragments.parquet`, relative to the traces root.
 *
 * @property path Parsed as a URI, so it must not contain spaces, `%` or a drive letter.
 * @property efficient Whether to load it through the efficient loader, which needs `num_fragments`.
 */
@Serializable
data class GridTrace(
    val name: String,
    val path: String,
    val hosts: List<Int>,
    val efficient: Boolean = false,
)

/** Which tables a point exports. */
@Serializable
enum class TableSet(val files: List<OutputFileSpec>) {
    ALL(OutputFileSpec.entries),
    HOST_ONLY(listOf(OutputFileSpec.HOST)),
    NONE(emptyList()),
}

/** The garbage collector a point runs under; [DEFAULT] adds no flag and lets the JVM's ergonomics choose. */
@Serializable
enum class Collector(val flag: String) {
    DEFAULT(""),
    SERIAL("-XX:+UseSerialGC"),
    G1("-XX:+UseG1GC"),
    PARALLEL("-XX:+UseParallelGC"),
}

/** One trace with one value for every setting; a run measures it once. */
data class GridPoint(
    val trace: GridTrace,
    val hosts: Int,
    val exportIntervalMinutes: Int,
    val tables: TableSet,
    val sampleFraction: Double,
    val collector: Collector,
    val heap: HeapChoice,
) {
    /** Stable across runs, and safe as a file name. */
    val id: String
        get() =
            listOf(
                trace.name,
                "h$hosts",
                "i${exportIntervalMinutes}m",
                tables.name.lowercase(),
                "s$sampleFraction",
                collector.name.lowercase(),
                heapLabel(heap),
            ).joinToString("-").replace(UNSAFE_IN_FILE_NAMES, "_")
}

/** How a point's heap is chosen: a fixed measurement heap, or a multiple of what the shipped model predicts. */
sealed interface HeapChoice {
    data class Measure(val mb: Int) : HeapChoice

    data class Factor(val factor: Double) : HeapChoice
}

fun heapMb(
    choice: HeapChoice,
    predictedMb: Double,
): Int =
    when (choice) {
        is HeapChoice.Measure -> choice.mb
        is HeapChoice.Factor -> ceil(choice.factor * predictedMb).toInt().coerceAtLeast(MIN_HEAP_MB)
    }

private fun heapLabel(choice: HeapChoice): String =
    when (choice) {
        is HeapChoice.Measure -> "measure"
        is HeapChoice.Factor -> "f${choice.factor}"
    }

private val UNSAFE_IN_FILE_NAMES = Regex("[^A-Za-z0-9._-]")
