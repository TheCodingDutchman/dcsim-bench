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

import org.apache.hadoop.conf.Configuration
import org.apache.parquet.example.data.Group
import org.apache.parquet.example.data.GroupWriter
import org.apache.parquet.hadoop.ParquetFileReader
import org.apache.parquet.hadoop.ParquetFileWriter
import org.apache.parquet.hadoop.api.WriteSupport
import org.apache.parquet.hadoop.example.GroupReadSupport
import org.apache.parquet.hadoop.metadata.CompressionCodecName
import org.apache.parquet.io.api.Binary
import org.apache.parquet.io.api.RecordConsumer
import org.apache.parquet.schema.MessageType
import org.opendc.sdk.model.resource.NamedReference
import org.opendc.sdk.model.resource.ResourceReference
import org.opendc.sdk.model.resource.UriReference
import org.opendc.sdk.model.workload.EfficientTraceWorkloadSpec
import org.opendc.sdk.model.workload.InlineWorkloadSpec
import org.opendc.sdk.model.workload.TraceWorkloadSpec
import org.opendc.sdk.model.workload.WorkloadSpec
import org.opendc.trace.parquet.LocalInputFile
import org.opendc.trace.parquet.LocalParquetReader
import org.opendc.trace.parquet.LocalParquetWriter
import java.nio.file.Files
import java.nio.file.Path

private const val TASKS_FILE = "tasks.parquet"
private const val FRAGMENTS_FILE = "fragments.parquet"
private const val MEMORY_COLUMN = "mem_capacity"

/** OpenDC 2 divides the memory of a task by this number, to get from kB to the unit it simulates in. */
private const val OPENDC2_MEMORY_DIVISOR = 1000

/**
 * Writes the trace of [workload] into [target] as OpenDC 2 reads it.
 *
 * A trace holds the memory of a task in MiB, as OpenDC 3 reads it.
 * OpenDC 2 expects it in kB, so the copy holds a thousand times the number, which OpenDC 2 divides back.
 * Only the tasks are written again. The fragments, which are the bulk of a trace, are linked.
 *
 * @param tracesRoot The directory that the path of the trace is relative to.
 * @throws IllegalArgumentException for a workload that is not a trace in a directory, or whose fragments are not one file.
 */
fun writeOpendc2Trace(
    workload: WorkloadSpec,
    tracesRoot: Path,
    target: Path,
) {
    val stored = workload.asOpendc2Trace().source.under(tracesRoot).toAbsolutePath()
    val fragments = stored.resolve(FRAGMENTS_FILE)

    // The profiler removes a workspace with all that is under it, and that removal follows a link to a directory.
    require(Files.isRegularFile(fragments)) { "$fragments is not a file, so a run on OpenDC 2 cannot link to it" }

    Files.createDirectories(target)
    Files.createSymbolicLink(target.resolve(FRAGMENTS_FILE), fragments)

    val tasks = stored.resolve(TASKS_FILE)
    val schema = ParquetFileReader.open(LocalInputFile(tasks)).use { it.footer.fileMetaData.schema }
    val writer =
        LocalParquetWriter.builder(target.resolve(TASKS_FILE), TasksForOpendc2(schema))
            .withCompressionCodec(CompressionCodecName.SNAPPY)
            .withWriteMode(ParquetFileWriter.Mode.OVERWRITE)
            .build()

    writer.use {
        LocalParquetReader(tasks, GroupReadSupport()).use { reader ->
            generateSequence { reader.read() }.forEach(writer::write)
        }
    }
}

/**
 * This workload as OpenDC 2 reads it.
 * OpenDC 2 has one loader, which also reads a trace made for the efficient loader of the SDK.
 *
 * @throws IllegalArgumentException for a workload that is not a trace.
 */
internal fun WorkloadSpec.asOpendc2Trace(): TraceWorkloadSpec =
    when (this) {
        is TraceWorkloadSpec -> this
        is EfficientTraceWorkloadSpec ->
            TraceWorkloadSpec(
                source = source,
                sampleFraction = sampleFraction,
                submissionTime = submissionTime,
                scalingPolicy = scalingPolicy,
                deferAll = deferAll,
            )
        is InlineWorkloadSpec -> throw IllegalArgumentException("OpenDC 2 reads its workload from a trace, and this one is inline")
    }

private fun ResourceReference.under(root: Path): Path =
    when (this) {
        is UriReference -> root.resolve(uri)
        is NamedReference -> throw IllegalArgumentException(
            "OpenDC 2 reads a trace from a directory, and '$name' is the name of a resource",
        )
    }

private class TasksForOpendc2(private val schema: MessageType) : WriteSupport<Group>() {
    private lateinit var tasks: GroupWriter

    override fun init(configuration: Configuration): WriteContext = WriteContext(schema, emptyMap())

    override fun prepareForWrite(recordConsumer: RecordConsumer) {
        tasks = GroupWriter(MemoryForOpendc2(recordConsumer), schema)
    }

    override fun write(task: Group) = tasks.write(task)
}

/** Passes every value on as it is, but for the memory of a task. */
private class MemoryForOpendc2(private val out: RecordConsumer) : RecordConsumer() {
    private var inMemoryColumn = false

    override fun startField(
        field: String,
        index: Int,
    ) {
        inMemoryColumn = field == MEMORY_COLUMN
        out.startField(field, index)
    }

    override fun addLong(value: Long) = out.addLong(if (inMemoryColumn) value * OPENDC2_MEMORY_DIVISOR else value)

    override fun addDouble(value: Double) = out.addDouble(if (inMemoryColumn) value * OPENDC2_MEMORY_DIVISOR else value)

    override fun addInteger(value: Int) = out.addInteger(value)

    override fun addBoolean(value: Boolean) = out.addBoolean(value)

    override fun addBinary(value: Binary) = out.addBinary(value)

    override fun addFloat(value: Float) = out.addFloat(value)

    override fun startMessage() = out.startMessage()

    override fun endMessage() = out.endMessage()

    override fun endField(
        field: String,
        index: Int,
    ) = out.endField(field, index)

    override fun startGroup() = out.startGroup()

    override fun endGroup() = out.endGroup()

    override fun flush() = out.flush()
}
