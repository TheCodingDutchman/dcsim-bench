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

import org.opendc.bench.grid.GridPoint
import java.time.Instant

data class DispatchRecords(
    val experiments: List<ExperimentRecord>,
    val attempts: List<AttemptRecord>,
    val executions: List<ExecutionRecord>,
) {
    fun summary(): List<String> {
        val runs = attempts.distinctBy { Triple(it.experiment, it.scenario, it.point.seed) }
        val tried = attempts.mapNotNull { it.attempt }
        val outcomes = tried.groupingBy { attempt -> (attempt.outcome as? AttemptOutcome.Failed)?.reason ?: attempt.outcome.label }
        val firstSucceeded = tried.count { it.attempt == 1 && it.outcome == AttemptOutcome.Succeeded }

        return listOf(
            "${experiments.size} experiment(s): ${counts(experiments.groupingBy { it.state }.eachCount())}",
            "${runs.size} run(s): ${counts(runs.groupingBy { it.runState }.eachCount())}",
            "${tried.size} attempt(s): ${counts(outcomes.eachCount())}",
            "$firstSucceeded of ${runs.size} run(s) succeeded at their first attempt",
        )
    }

    private fun counts(byLabel: Map<String, Int>): String =
        byLabel.entries.sortedByDescending { it.value }.joinToString(", ") { (label, count) -> "$count $label" }.ifEmpty { "none" }
}

/**
 * @property id Empty for an experiment the server refused.
 * @property state As the server reports it, or `refused` or `deleted`.
 * @property note Why the server refused it.
 */
data class ExperimentRecord(
    val name: String,
    val id: String,
    val state: String,
    val runs: Int,
    val estimatedSimulationSeconds: Double?,
    val submittedAt: String?,
    val note: String = "",
)

/**
 * One attempt at one run, or a run that was never attempted, for which [attempt] is null.
 *
 * @property scenario The index of the run's scenario in its experiment on the server.
 * @property unit Null when the account may not read executions.
 */
data class AttemptRecord(
    val point: GridPoint,
    val experiment: String,
    val scenario: Int,
    val runState: String,
    val attempt: RunAttempt?,
    val unit: CarriedUnit?,
)

/** @property startedAt Null when no look at the platform found the execution running. */
data class ExecutionRecord(
    val experiment: String,
    val execution: Execution,
    val startedAt: String?,
)

data class CapacitySample(
    val time: Instant,
    val capacity: Capacity,
    val live: List<Execution>,
)
