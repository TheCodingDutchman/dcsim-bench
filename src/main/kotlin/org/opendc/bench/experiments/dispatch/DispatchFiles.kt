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

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

const val EXPERIMENTS_FILE = "experiments.csv"
const val ATTEMPTS_FILE = "attempts.csv"
const val EXECUTIONS_FILE = "executions.csv"
const val CAPACITY_FILE = "capacity.csv"
const val STARTS_FILE = "execution-starts.json"
const val TRACES_FILE = "traces.json"

/** Executions, capacity and starts are an administrator's to read, so a dispatch by anybody else writes none of them. */
object DispatchFiles {
    private val EXPERIMENT_COLUMNS =
        listOf("experiment", "experiment_id", "state", "runs", "estimated_simulation_s", "submitted_at", "note")

    private val ATTEMPT_COLUMNS =
        listOf(
            "point", "experiment", "scenario", "seed", "trace", "loader", "hosts", "allocation_policy", "failure_model",
            "checkpoint_model", "export_interval_s", "tables", "sample_fraction", "run_state", "attempt", "execution_id",
            "outcome", "reason", "message", "estimated_peak_memory_mb", "estimated_s",
        )

    private val EXECUTION_COLUMNS =
        listOf(
            "execution_id", "experiment", "attempt", "cores", "memory_request_mb", "time_limit_s", "units",
            "estimated_makespan_s", "created_at", "started_at", "settled_at", "state", "reason", "message",
        )

    private val CAPACITY_COLUMNS =
        listOf(
            "time", "total_cores", "allocated_cores", "total_memory_mb", "allocated_memory_mb", "slot_cores", "slot_memory_mb",
            "executions_queued", "executions_submitted", "executions_running",
        )

    private const val SECONDS_PER_MINUTE = 60

    private val STARTS_FORMAT = MapSerializer(String.serializer(), String.serializer())
    private val STARTS_JSON = Json { prettyPrint = true }

    fun write(
        dir: Path,
        records: DispatchRecords,
        administrator: Boolean,
    ) {
        writeCsv(dir.resolve(EXPERIMENTS_FILE), EXPERIMENT_COLUMNS, records.experiments.map(::cells))
        writeCsv(dir.resolve(ATTEMPTS_FILE), ATTEMPT_COLUMNS, records.attempts.map(::cells))
        if (administrator) {
            writeCsv(dir.resolve(EXECUTIONS_FILE), EXECUTION_COLUMNS, records.executions.map(::cells))
        }
    }

    fun appendCapacity(
        dir: Path,
        sample: CapacitySample,
    ) {
        val file = dir.resolve(CAPACITY_FILE)
        Files.createDirectories(dir)

        val header = if (Files.exists(file)) emptyList() else listOf(CAPACITY_COLUMNS.joinToString(","))
        Files.write(file, header + line(cells(sample)), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }

    fun readStarts(dir: Path): Map<String, String> {
        val file = dir.resolve(STARTS_FILE)
        return if (Files.exists(file)) STARTS_JSON.decodeFromString(STARTS_FORMAT, Files.readString(file)) else emptyMap()
    }

    fun writeStarts(
        dir: Path,
        starts: Map<String, String>,
    ) = replace(dir.resolve(STARTS_FILE), STARTS_JSON.encodeToString(STARTS_FORMAT, starts.toSortedMap()))

    private fun cells(record: ExperimentRecord): List<String> =
        listOf(
            record.name,
            record.id,
            record.state,
            record.runs.toString(),
            record.estimatedSimulationSeconds?.toString().orEmpty(),
            record.submittedAt.orEmpty(),
            record.note,
        )

    private fun cells(record: AttemptRecord): List<String> {
        val point = record.point
        val attempt = record.attempt
        val failure = attempt?.outcome as? AttemptOutcome.Failed

        return listOf(
            point.scenarioId,
            record.experiment,
            record.scenario.toString(),
            point.seed.toString(),
            point.workload.name,
            if (point.workload.efficient) "efficient-trace" else "trace",
            point.hosts.toString(),
            point.allocationPolicy.name,
            point.failureModel.name,
            point.checkpointModel.name,
            (point.exportIntervalMinutes * SECONDS_PER_MINUTE).toString(),
            point.tables.name,
            point.sampleFraction.toString(),
            record.runState,
            attempt?.attempt?.toString().orEmpty(),
            attempt?.executionId.orEmpty(),
            attempt?.outcome?.label.orEmpty(),
            failure?.reason.orEmpty(),
            failure?.message.orEmpty(),
            record.unit?.estimatedPeakMemoryMb?.toString().orEmpty(),
            record.unit?.estimatedSeconds?.toString().orEmpty(),
        )
    }

    private fun cells(record: ExecutionRecord): List<String> {
        val execution = record.execution
        val ended = execution.phase as? ExecutionPhase.Ended

        return listOf(
            execution.id,
            record.experiment,
            execution.attempt.toString(),
            execution.cores.toString(),
            execution.memoryRequestMb.toString(),
            execution.timeLimitSeconds.toString(),
            execution.unitCount.toString(),
            execution.estimatedMakespanSeconds.toString(),
            execution.createdAt,
            record.startedAt.orEmpty(),
            ended?.settledAt.orEmpty(),
            ended?.state.orEmpty(),
            ended?.reason.orEmpty(),
            ended?.message.orEmpty(),
        )
    }

    private fun cells(sample: CapacitySample): List<String> {
        val capacity = sample.capacity
        val phases = sample.live.groupingBy { it.phase::class }.eachCount()

        return listOf(
            sample.time.toString(),
            capacity.totalCores.toString(),
            capacity.allocatedCores.toString(),
            capacity.totalMemoryMb.toString(),
            capacity.allocatedMemoryMb.toString(),
            capacity.slotCores.toString(),
            capacity.slotMemoryMb.toString(),
            (phases[ExecutionPhase.Queued::class] ?: 0).toString(),
            (phases[ExecutionPhase.Submitted::class] ?: 0).toString(),
            (phases[ExecutionPhase.Running::class] ?: 0).toString(),
        )
    }

    private fun writeCsv(
        file: Path,
        columns: List<String>,
        rows: List<List<String>>,
    ) = replace(file, (listOf(columns.joinToString(",")) + rows.map(::line)).joinToString("\n", postfix = "\n"))

    private fun replace(
        file: Path,
        text: String,
    ) {
        Files.createDirectories(file.toAbsolutePath().parent)

        val staging = file.resolveSibling("${file.fileName}.tmp")
        Files.writeString(staging, text)
        Files.move(staging, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun line(cells: List<String>): String = cells.joinToString(",") { quoted(it) }

    private fun quoted(cell: String): String =
        if (cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"${cell.replace("\"", "\"\"")}\"" else cell
}
