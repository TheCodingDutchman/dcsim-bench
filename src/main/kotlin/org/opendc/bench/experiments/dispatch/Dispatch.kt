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

import mu.KotlinLogging
import org.opendc.bench.grid.GridPoint
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

data class DispatchJob(
    val experiments: List<PlannedExperiment>,
    val api: OpendcApi,
    val project: String,
    val tracesRoot: Path,
    val out: Path,
    val work: Path = out.resolve("work"),
    val pollInterval: Duration = Duration.ofSeconds(5),
    val patience: Duration = Duration.ofMinutes(10),
)

/**
 * Runs the planned experiments on the server and records how it estimated, packed and retried
 * each of their runs.
 *
 * Every experiment is created before the first is submitted, so that all of them reach the queue
 * together. An experiment the project holds already is followed rather than created again, so a
 * dispatch that was stopped resumes when it runs again with the same project. Stopping a dispatch
 * leaves its experiments running on the server.
 */
fun dispatch(job: DispatchJob): DispatchRecords {
    val projectId = job.api.projectNamed(job.project)
    val administrator = job.api.isAdministrator()
    if (!administrator) {
        logger.warn { "The account is not an administrator, so neither its executions nor the platform's capacity are recorded" }
    }

    val records = Dispatch(job, projectId, administrator).run()
    DispatchFiles.write(job.out, records, administrator)
    return records
}

private class Dispatch(
    private val job: DispatchJob,
    private val projectId: String,
    private val administrator: Boolean,
) {
    private val api = job.api
    private val library = TraceLibrary(api, job.tracesRoot, job.work, job.out.resolve(TRACES_FILE))

    fun run(): DispatchRecords {
        val placements = place()
        val started = follow(placements.filterIsInstance<Placement.Placed>())
        return collect(placements, started)
    }

    private fun place(): List<Placement> {
        val held = api.experimentsIn(projectId).associateBy { it.name }
        val placements = mutableMapOf<String, Placement>()

        for (experiment in job.experiments) {
            val found = held[experiment.name] ?: continue

            if (found.state == ExperimentState.DRAFT) {
                api.delete(found.id)
                continue
            }

            experiment.pointsOf(api.experiment(found.id).decodedSpec(), library::slugOf)
            placements[experiment.name] = Placement.Placed(experiment, found.id)
        }

        if (placements.isNotEmpty()) {
            logger.info { "${placements.size} experiment(s) are in the project already, and are followed as they are" }
        }

        val drafts = job.experiments.filter { it.name !in placements }.map { it to createDraft(it) }
        if (drafts.isNotEmpty()) {
            logger.info {
                "Submitting ${drafts.size} experiment(s) with ${
                    drafts.sumOf { (experiment, _) ->
                        experiment.points.size
                    }
                } runs"
            }
        }

        for ((experiment, draftId) in drafts) {
            placements[experiment.name] = submit(experiment, draftId)
        }

        return job.experiments.map { placements.getValue(it.name) }
    }

    private fun createDraft(experiment: PlannedExperiment): String {
        val draft = api.createExperiment(projectId, experiment.name, experiment.spec(library::slugOf))

        try {
            experiment.pointsOf(draft.decodedSpec(), library::slugOf)
        } catch (e: IllegalArgumentException) {
            api.delete(draft.id)
            throw e
        }

        return draft.id
    }

    private fun submit(
        experiment: PlannedExperiment,
        draftId: String,
    ): Placement =
        try {
            api.submit(draftId)
            logger.info { "${experiment.name}: submitted, ${experiment.points.size} runs" }
            Placement.Placed(experiment, draftId)
        } catch (e: ApiFailure) {
            if (e.status >= HTTP_SERVER_ERROR) {
                throw e
            }

            runCatching { api.delete(draftId) }
            logger.warn { "${experiment.name}: refused: ${e.message}" }
            Placement.Refused(experiment, e)
        }

    private fun follow(placed: List<Placement.Placed>): Map<String, String> {
        val names = placed.associate { it.id to it.planned.name }
        val ended = mutableSetOf<String>()
        val started = DispatchFiles.readStarts(job.out).toMutableMap()
        var answered = Instant.now()

        while (ended.size < names.size) {
            try {
                val listed = api.experimentsIn(projectId).associate { it.id to it.state }
                for (id in names.keys - ended) {
                    // The listing is paged newest first, so an experiment created meanwhile can push one off its page
                    val state = listed[id] ?: storedExperiment(id)?.state
                    if (state == null || state.isTerminal) {
                        ended += id
                        logger.info {
                            "${
                                names.getValue(
                                    id,
                                )
                            }: ${state?.name?.lowercase() ?: "deleted"}, ${ended.size} of ${names.size} ended"
                        }
                    }
                }

                if (administrator) {
                    lookAtPlatform(names.keys, started)
                }
                answered = Instant.now()
            } catch (e: IOException) {
                bearWith(e, answered)
            } catch (e: ApiFailure) {
                if (e.status < HTTP_SERVER_ERROR) {
                    throw e
                }
                bearWith(e, answered)
            }

            if (ended.size < names.size) {
                Thread.sleep(job.pollInterval.toMillis())
            }
        }

        return started
    }

    /**
     * Samples the capacity and notes the start of each execution found running, which the server
     * tells only while it runs. Both are written as they are seen, since nothing recovers them later.
     */
    private fun lookAtPlatform(
        experiments: Set<String>,
        started: MutableMap<String, String>,
    ) {
        val capacity = api.capacity()
        val live = api.liveExecutions()

        val starts =
            live.filter { it.experimentId in experiments && it.id !in started }.mapNotNull { execution ->
                (execution.phase as? ExecutionPhase.Running)?.let { execution.id to it.startedAt }
            }
        if (starts.isNotEmpty()) {
            started += starts
            DispatchFiles.writeStarts(job.out, started)
        }

        DispatchFiles.appendCapacity(job.out, CapacitySample(Instant.now(), capacity, live))
    }

    private fun bearWith(
        failure: Exception,
        answered: Instant,
    ) {
        if (Duration.between(answered, Instant.now()) > job.patience) {
            throw IOException(
                "The server has not answered for ${job.patience}; run the dispatch again to resume it",
                failure,
            )
        }
        logger.warn { "The server did not answer: ${failure.message}" }
    }

    private fun collect(
        placements: List<Placement>,
        started: Map<String, String>,
    ): DispatchRecords {
        val experiments = mutableListOf<ExperimentRecord>()
        val runs = mutableListOf<RunRecord>()

        for (placement in placements) {
            val planned = placement.planned
            when (placement) {
                is Placement.Refused -> {
                    val reasons = (listOf(placement.failure.title) + placement.failure.issues).joinToString("; ")
                    experiments +=
                        ExperimentRecord(
                            planned.name,
                            "",
                            "refused",
                            planned.points.size,
                            null,
                            null,
                            reasons,
                        )
                }

                is Placement.Placed -> {
                    val stored = storedExperiment(placement.id)
                    if (stored == null) {
                        experiments +=
                            ExperimentRecord(
                                planned.name,
                                placement.id,
                                "deleted",
                                planned.points.size,
                                null,
                                null,
                            )
                        continue
                    }

                    experiments +=
                        ExperimentRecord(
                            name = planned.name,
                            id = stored.id,
                            state = stored.state.name.lowercase(),
                            runs = planned.points.size,
                            estimatedSimulationSeconds = stored.estimate.estimatedSimulationSeconds,
                            submittedAt = stored.submittedAt,
                        )
                    runs += runsOf(planned, stored)
                }
            }
        }

        val experimentOfExecution =
            runs.flatMap { run -> run.run.attempts.map { it.executionId to run.experiment } }.toMap()
        val executions =
            if (administrator) experimentOfExecution.keys.associateWith { api.execution(it) } else emptyMap()

        return DispatchRecords(
            experiments = experiments,
            attempts = runs.flatMap { it.attempts(executions) },
            executions =
                executions.values
                    .map {
                        ExecutionRecord(
                            experimentOfExecution.getValue(it.execution.id),
                            it.execution,
                            started[it.execution.id],
                        )
                    }
                    .sortedBy { it.execution.createdAt },
        )
    }

    private fun runsOf(
        planned: PlannedExperiment,
        stored: ServerExperiment,
    ): List<RunRecord> {
        val pointOf =
            planned.pointsOf(stored.decodedSpec(), library::slugOf).associate { (scenario, point) ->
                (scenario.id to scenario.seed) to point
            }
        val scenarios = pointOf.keys.map { (index, _) -> index }.distinct()

        return scenarios.flatMap { index ->
            api.scenario(stored.id, index).runs.map { run ->
                RunRecord(
                    planned.name,
                    index,
                    pointOf.getValue(index to run.seed),
                    run,
                )
            }
        }
    }

    private fun storedExperiment(id: String): ServerExperiment? =
        try {
            api.experiment(id)
        } catch (e: ApiFailure) {
            if (e.status != HTTP_NOT_FOUND) {
                throw e
            }
            null
        }

    private companion object {
        const val HTTP_NOT_FOUND = 404
        const val HTTP_SERVER_ERROR = 500
    }
}

private sealed interface Placement {
    val planned: PlannedExperiment

    data class Placed(
        override val planned: PlannedExperiment,
        val id: String,
    ) : Placement

    data class Refused(
        override val planned: PlannedExperiment,
        val failure: ApiFailure,
    ) : Placement
}

private data class RunRecord(
    val experiment: String,
    val scenario: Int,
    val point: GridPoint,
    val run: ScenarioRun,
) {
    fun attempts(executions: Map<String, ExecutionDetail>): List<AttemptRecord> {
        if (run.attempts.isEmpty()) {
            return listOf(AttemptRecord(point, experiment, scenario, run.state, null, null))
        }

        return run.attempts.map { attempt ->
            val unit =
                executions[attempt.executionId]?.units?.firstOrNull { it.scenarioIndex == scenario && it.seed == run.seed }
            AttemptRecord(point, experiment, scenario, run.state, attempt, unit)
        }
    }
}
