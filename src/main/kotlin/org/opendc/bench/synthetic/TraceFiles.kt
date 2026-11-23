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

import org.apache.hadoop.conf.Configuration
import org.apache.parquet.hadoop.ParquetFileWriter
import org.apache.parquet.hadoop.ParquetWriter
import org.apache.parquet.hadoop.api.WriteSupport
import org.apache.parquet.hadoop.metadata.CompressionCodecName
import org.apache.parquet.io.api.RecordConsumer
import org.apache.parquet.schema.MessageType
import org.apache.parquet.schema.PrimitiveType.PrimitiveTypeName
import org.apache.parquet.schema.Types
import org.opendc.bench.grid.HOST_CORE_GHZ
import org.opendc.trace.parquet.LocalParquetWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.SplittableRandom

/** The speed of a core of the simulated hosts, in MHz. A task can use its cores at this speed. */
const val CORE_MHZ = HOST_CORE_GHZ * 1000.0

/** What a task asks for per core. Sixteen tasks of one core take half of a host, so the cores of a host fill first. */
const val MEMORY_PER_CORE_MIB = 4096L

/** What the GPU of a task of a GPU trace can do, in MHz. */
private const val GPU_MHZ = 1000.0

/**
 * A usage is one of this many even steps of the capacity, above zero and below the capacity. The
 * few values compress the way the values of a real trace do.
 */
private const val LEVELS = 64

/**
 * Writes [trace] as `tasks.parquet` and `fragments.parquet` into [dir], in the workload format
 * OpenDC reads: the tasks in the order of submission, the fragments of each task together and in
 * the order of the tasks, and the number of fragments of each task beside it. Both loaders of
 * OpenDC can read the files.
 *
 * The files appear whole or not at all: they are written beside [dir] and moved into place.
 */
fun writeTrace(
    trace: SyntheticTrace,
    dir: Path,
) {
    val staging = dir.resolveSibling("${dir.fileName}.partial")
    staging.toFile().deleteRecursively()
    Files.createDirectories(staging)

    writer(staging.resolve("tasks.parquet"), TaskSupport(trace)).use { writer ->
        for (task in 0 until trace.tasks) {
            writer.write(task)
        }
    }

    val row = FragmentRow()
    writer(staging.resolve("fragments.parquet"), FragmentSupport(trace.gpu)).use { writer ->
        for (task in 0 until trace.tasks) {
            writeFragments(writer, trace, task, row)
        }
    }

    dir.toFile().deleteRecursively()
    Files.move(staging, dir, StandardCopyOption.ATOMIC_MOVE)
}

private fun <T> writer(
    file: Path,
    support: WriteSupport<T>,
): ParquetWriter<T> =
    LocalParquetWriter.builder(file, support)
        .withCompressionCodec(CompressionCodecName.SNAPPY)
        .withWriteMode(ParquetFileWriter.Mode.OVERWRITE)
        .build()

/** One row per task, from the task's number. The columns are those of OpenDC's task schema, required where it requires them. */
private class TaskSupport(private val trace: SyntheticTrace) : WriteSupport<Int>() {
    private val schema =
        Types.buildMessage().apply {
            required(PrimitiveTypeName.INT32).named("id")
            // Epoch milliseconds as a plain number, as the real traces and the v6_2 schema of opendc-traces store them
            required(PrimitiveTypeName.INT64).named("submission_time")
            required(PrimitiveTypeName.INT64).named("duration")
            required(PrimitiveTypeName.INT32).named("cpu_count")
            required(PrimitiveTypeName.DOUBLE).named("cpu_capacity")
            required(PrimitiveTypeName.INT64).named("mem_capacity")
            if (trace.gpu) {
                optional(PrimitiveTypeName.INT32).named("gpu_count")
                optional(PrimitiveTypeName.DOUBLE).named("gpu_capacity")
            }
            optional(PrimitiveTypeName.INT32).named("num_fragments")
        }.named("resource")

    private lateinit var out: RecordConsumer

    override fun init(configuration: Configuration): WriteContext = WriteContext(schema, emptyMap())

    override fun prepareForWrite(recordConsumer: RecordConsumer) {
        out = recordConsumer
    }

    override fun write(task: Int) {
        out.startMessage()

        out.field(schema, "id") { addInteger(task) }
        out.field(schema, "submission_time") { addLong(START_MS + trace.submissionMs(task)) }
        out.field(schema, "duration") { addLong(trace.taskMs) }
        out.field(schema, "cpu_count") { addInteger(trace.cores) }
        out.field(schema, "cpu_capacity") { addDouble(trace.cores * CORE_MHZ) }
        out.field(schema, "mem_capacity") { addLong(trace.cores * MEMORY_PER_CORE_MIB) }
        if (trace.gpu) {
            out.field(schema, "gpu_count") { addInteger(1) }
            out.field(schema, "gpu_capacity") { addDouble(GPU_MHZ) }
        }
        out.field(schema, "num_fragments") { addInteger(trace.fragmentsOf(task)) }

        out.endMessage()
    }
}

/**
 * Writes the fragments of [task] through [row]. The usages follow from the task's number alone, so
 * that a name always means the same files.
 */
private fun writeFragments(
    writer: ParquetWriter<FragmentRow>,
    trace: SyntheticTrace,
    task: Int,
    row: FragmentRow,
) {
    val cpu = Levels(SplittableRandom(task.toLong()), trace.steady)
    val gpu = Levels(SplittableRandom(task.toLong().inv()), trace.steady)
    val capacity = trace.cores * CORE_MHZ

    row.task = task
    for (duration in trace.fragmentDurations(task)) {
        row.duration = duration
        row.cpuUsage = capacity * cpu.next() / LEVELS
        row.gpuUsage = GPU_MHZ * gpu.next() / LEVELS
        writer.write(row)
    }
}

/** One fragment, filled anew for every row, so that a trace of a billion fragments allocates nothing per row. */
private class FragmentRow {
    var task = 0
    var duration = 0L
    var cpuUsage = 0.0
    var gpuUsage = 0.0
}

private class FragmentSupport(private val gpu: Boolean) : WriteSupport<FragmentRow>() {
    private val schema =
        Types.buildMessage().apply {
            required(PrimitiveTypeName.INT32).named("id")
            required(PrimitiveTypeName.INT64).named("duration")
            required(PrimitiveTypeName.DOUBLE).named("cpu_usage")
            if (gpu) {
                optional(PrimitiveTypeName.DOUBLE).named("gpu_usage")
            }
        }.named("resource_state")

    private lateinit var out: RecordConsumer

    override fun init(configuration: Configuration): WriteContext = WriteContext(schema, emptyMap())

    override fun prepareForWrite(recordConsumer: RecordConsumer) {
        out = recordConsumer
    }

    override fun write(row: FragmentRow) {
        out.startMessage()

        out.field(schema, "id") { addInteger(row.task) }
        out.field(schema, "duration") { addLong(row.duration) }
        out.field(schema, "cpu_usage") { addDouble(row.cpuUsage) }
        if (gpu) {
            out.field(schema, "gpu_usage") { addDouble(row.gpuUsage) }
        }

        out.endMessage()
    }
}

/** The usage levels of one task: one level for a steady task, and otherwise a level that differs from the last each time. */
private class Levels(
    private val random: SplittableRandom,
    private val steady: Boolean,
) {
    private var last = 0

    fun next(): Int {
        if (steady && last != 0) {
            return last
        }

        val drawn = 1 + random.nextInt(LEVELS - 1)
        last = if (drawn == last) drawn % (LEVELS - 1) + 1 else drawn
        return last
    }
}

private inline fun RecordConsumer.field(
    schema: MessageType,
    name: String,
    value: RecordConsumer.() -> Unit,
) {
    val index = schema.getFieldIndex(name)
    startField(name, index)
    value()
    endField(name, index)
}
