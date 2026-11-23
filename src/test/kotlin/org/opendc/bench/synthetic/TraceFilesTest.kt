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

import org.apache.parquet.hadoop.ParquetFileReader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.opendc.bench.grid.Collector
import org.opendc.bench.grid.GridCheckpoint
import org.opendc.bench.grid.GridFailure
import org.opendc.bench.grid.GridPoint
import org.opendc.bench.grid.GridPolicy
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.TableSet
import org.opendc.bench.grid.scenario
import org.opendc.bench.trace.TraceReading
import org.opendc.bench.trace.inspectTrace
import org.opendc.common.units.Timestamp
import org.opendc.sdk.model.failure.NoFailureSpec
import org.opendc.sdk.model.scheduler.PrefabAllocationPolicySpec
import org.opendc.sdk.model.telemetry.OutputFileSpec
import org.opendc.sdk.model.workload.loader.ComputeWorkloadLoader
import org.opendc.sdk.model.workload.loader.EfficientWorkloadLoader
import org.opendc.sdk.runner.OpenDC
import org.opendc.sdk.runner.provision.FileSystemResourceProvisioner
import org.opendc.sdk.runner.telemetry.sink.InMemorySink
import org.opendc.simulator.compute.task.SimTask
import org.opendc.simulator.compute.workload.trace.TraceFragment
import org.opendc.simulator.compute.workload.trace.TraceWorkload
import org.opendc.trace.parquet.LocalInputFile
import java.nio.file.Path

/**
 * A generated trace is only worth measuring if OpenDC reads it as the properties say, with either
 * loader, and runs every task of it, since a dropped task would make a run look cheap.
 */
class TraceFilesTest {
    @TempDir
    lateinit var dir: Path

    private val small = SyntheticTrace(entry = "small", tasks = 6, fragments = 30, taskMinutes = 10, tasksAtOnce = 3)

    private fun generated(trace: SyntheticTrace): Path = dir.resolve(trace.filesName).also { writeTrace(trace, it) }

    private fun fragments(task: SimTask): List<TraceFragment> {
        val workload = task.workload as TraceWorkload
        return (0 until workload.length).map { workload.getFragment(it) }
    }

    /** Each column as `<repetition> <type>`, and its logical type if it has one, as the footer of [file] declares it. */
    private fun columns(file: Path): Map<String, String> =
        ParquetFileReader.open(LocalInputFile(file)).use { reader ->
            reader.footer.fileMetaData.schema.fields.associate { field ->
                val logical = field.logicalTypeAnnotation?.let { " $it" } ?: ""
                field.name to "${field.repetition} ${field.asPrimitiveType().primitiveTypeName}$logical"
            }
        }

    @Test
    fun `a generated trace has the rows and the span that its shape says`() {
        assertEquals(TraceReading.Readable(small.shape), inspectTrace(generated(small)))
    }

    @Test
    fun `the columns are those of the v6_2 workload schema, as plain numbers, with only the optional ones nullable`() {
        val path = generated(small.copy(gpu = true))

        assertEquals(
            mapOf(
                "id" to "REQUIRED INT32",
                "submission_time" to "REQUIRED INT64",
                "duration" to "REQUIRED INT64",
                "cpu_count" to "REQUIRED INT32",
                "cpu_capacity" to "REQUIRED DOUBLE",
                "mem_capacity" to "REQUIRED INT64",
                "gpu_count" to "OPTIONAL INT32",
                "gpu_capacity" to "OPTIONAL DOUBLE",
                "num_fragments" to "OPTIONAL INT32",
            ),
            columns(path.resolve("tasks.parquet")),
        )
        assertEquals(
            mapOf(
                "id" to "REQUIRED INT32",
                "duration" to "REQUIRED INT64",
                "cpu_usage" to "REQUIRED DOUBLE",
                "gpu_usage" to "OPTIONAL DOUBLE",
            ),
            columns(path.resolve("fragments.parquet")),
        )
    }

    @Test
    fun `a trace without GPUs has no GPU columns`() {
        val path = generated(small)

        assertTrue("gpu_count" !in columns(path.resolve("tasks.parquet")))
        assertTrue("gpu_usage" !in columns(path.resolve("fragments.parquet")))
    }

    @Test
    fun `each task is what the properties say`() {
        val tasks = ComputeWorkloadLoader(generated(small.copy(cores = 4)).toFile()).load()

        assertEquals((0 until 6).toList(), tasks.map { it.id })
        for (task in tasks) {
            assertEquals(Timestamp.ofEpochMs(START_MS + small.submissionMs(task.id)), task.submittedAt)
            assertEquals(4, task.cpuCoreCount)
            assertEquals(small.fragmentDurations(task.id).toList(), fragments(task).map { it.duration() })

            val capacity = 4 * CORE_MHZ
            assertTrue(fragments(task).all { it.cpuUsage() > 0.0 && it.cpuUsage() < capacity }, "usage within the task's cores")
        }
    }

    @Test
    fun `both loaders read the same tasks from the same files`() {
        val path = generated(small)

        val standard = ComputeWorkloadLoader(path.toFile()).load()
        val efficient = EfficientWorkloadLoader(path.toFile()).load()

        assertEquals(standard.map { it.id to fragments(it) }, efficient.map { it.id to fragments(it) })
    }

    @Test
    fun `a steady task keeps one usage, and any other changes it at every fragment`() {
        val steady = ComputeWorkloadLoader(generated(small.copy(steady = true)).toFile()).load()
        val changing = ComputeWorkloadLoader(generated(small).toFile()).load()

        assertTrue(steady.all { task -> fragments(task).map { it.cpuUsage() }.distinct().size == 1 })
        assertTrue(changing.all { task -> fragments(task).zipWithNext().all { (a, b) -> a.cpuUsage() != b.cpuUsage() } })
    }

    @Test
    fun `every fragment of a GPU trace uses the GPU`() {
        val tasks = EfficientWorkloadLoader(generated(small.copy(gpu = true)).toFile()).load()

        assertTrue(tasks.all { task -> fragments(task).all { it.gpuUsage() > 0.0 } })
    }

    @Test
    fun `OpenDC runs every task of a generated trace to its end, with either loader and with GPUs`() {
        for (trace in listOf(small, small.copy(efficient = true), small.copy(gpu = true, efficient = true), small.copy(staggered = true))) {
            generated(trace)

            val end = simulate(trace, hosts = 1)

            assertEquals(6, end.tasksTotal, trace.name)
            assertEquals(6, end.tasksCompleted, trace.name)
        }
    }

    private fun simulate(
        trace: SyntheticTrace,
        hosts: Int,
    ) = OpenDC
        .builder()
        .provisioner(FileSystemResourceProvisioner(dir))
        .sink(InMemorySink(setOf(OutputFileSpec.SERVICE)))
        .parallelism(1)
        .build()
        .simulate(point(trace, hosts).scenario())
        .runs
        .single()
        .metrics!!
        .service
        .last()

    private fun point(
        trace: SyntheticTrace,
        hosts: Int,
    ) = GridPoint(
        workload = PointWorkload(name = trace.name, path = trace.filesName, efficient = trace.efficient, synthetic = trace),
        hosts = hosts,
        allocationPolicy = GridPolicy("mem", PrefabAllocationPolicySpec()),
        failureModel = GridFailure("nofail", NoFailureSpec),
        checkpointModel = GridCheckpoint("nockpt"),
        exportIntervalMinutes = 5,
        tables = TableSet.NONE,
        sampleFraction = 1.0,
        seed = 0,
        collector = Collector.DEFAULT,
        maxHeapMb = 1024,
        reference = true,
    )
}
