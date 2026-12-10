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

import kotlinx.serialization.json.Json
import org.opendc.sdk.model.validation.Validatable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** A grid with more points than this is taken for a mistake in its file. */
const val MAX_POINTS = 100_000

private val SAFE_NAME = Regex("[A-Za-z0-9._-]+")

private const val DECODER_UNKNOWN_TYPE_MESSAGE = "Polymorphic serializer was not found"

sealed interface GridReading {
    data class Read(val grid: Grid) : GridReading

    data class Rejected(val problems: List<String>) : GridReading
}

/**
 * Reads a grid strictly: an unknown key, also inside an OpenDC spec, is a problem.
 * The SDK's own reader would drop such a key and run a default in its place.
 */
fun readGrid(file: Path): GridReading {
    val grid =
        try {
            Json.decodeFromString(Grid.serializer(), Files.readString(file))
        } catch (e: IOException) {
            return GridReading.Rejected(listOf("the file could not be read: $e"))
        } catch (e: RuntimeException) {
            // The SDK's unit parser throws a bare RuntimeException for a time such as "1 fortnight"
            return GridReading.Rejected(listOf(oneLine(e)))
        }

    val problems = grid.problems()
    return if (problems.isEmpty()) GridReading.Read(grid) else GridReading.Rejected(problems)
}

/** @throws IllegalArgumentException naming every problem of [file] when it is not a grid that can be measured. */
fun readUsableGrid(file: Path): Grid =
    when (val reading = readGrid(file)) {
        is GridReading.Read -> reading.grid
        is GridReading.Rejected ->
            throw IllegalArgumentException("$file is not a grid that can be measured:\n" + reading.problems.joinToString("\n") { "  $it" })
    }

private fun oneLine(e: RuntimeException): String {
    val lines = e.message?.lines() ?: return e.javaClass.simpleName
    val spec = lines.getOrNull(1)?.removePrefix("JSON input: ")

    if (lines.first().startsWith(DECODER_UNKNOWN_TYPE_MESSAGE) && spec != null) {
        return "a spec has an unknown or missing \"type\": $spec"
    }
    return lines.first()
}

fun Grid.problems(): List<String> {
    val sources = workloadSources() + syntheticIssues()
    val written =
        emptyAxes() + hostlessWorkloads() + sources + unsafeNames() + repeatedNames() + repeatedValues() +
            sharedSpecs() + specIssues() + outOfRange()

    // Guards for the last two checks, which build every trace and point
    val count = pointCount()
    if (count > MAX_POINTS) {
        return written + "points: the grid has $count, more than the $MAX_POINTS it may have"
    }

    val traces = workloads.sumOf { it.traceCount() }
    if (traces > MAX_POINTS) {
        return written + "workloads: the synthetic properties make $traces traces, more than the $MAX_POINTS a grid may have"
    }

    if (sources.isNotEmpty()) {
        return written
    }

    return written + repeatedTraceNames() + sharedPointNames()
}

private fun Grid.emptyAxes(): List<String> =
    (mapOf("workloads" to workloads.size) + axisSizes()).filterValues { it == 0 }.keys.map { "$it: must not be empty" }

private fun Grid.hostlessWorkloads(): List<String> =
    workloads.filter { hostsOf(it).isEmpty() }.map { workload ->
        if (workload.hosts == null) {
            "workloads '${workload.name}': has no hosts, neither its own nor the grid's"
        } else {
            "workloads '${workload.name}' hosts: must not be empty"
        }
    }

private fun Grid.workloadSources(): List<String> =
    workloads.mapNotNull { workload ->
        val key = "workloads '${workload.name}'"
        when {
            workload.path == null && workload.synthetic == null -> "$key: needs a path or synthetic properties"
            workload.path != null && workload.synthetic != null -> "$key: has a path and synthetic properties, give it one of them"
            workload.synthetic != null && workload.efficient -> "$key efficient: list the loaders under synthetic instead"
            else -> null
        }
    }

private fun Grid.syntheticIssues(): List<String> =
    workloads.flatMap { workload ->
        workload.synthetic?.problems().orEmpty().map { "workloads '${workload.name}' synthetic.$it" }
    }

private fun Grid.unsafeNames(): List<String> =
    names().filterNot { (_, name) -> SAFE_NAME.matches(name) }.map { (key, name) ->
        "$key '$name': a name is made of letters, digits, '.', '_' and '-'"
    }

private fun Grid.repeatedNames(): List<String> = names().repeated().map { (key, name) -> "$key '$name': the name is used more than once" }

private fun Grid.repeatedValues(): List<String> {
    val values =
        hostCounts() +
            exportIntervalMinutes.map { "exportIntervalMinutes" to it } +
            tables.map { "tables" to it } +
            sampleFractions.map { "sampleFractions" to it } +
            seeds.map { "seeds" to it } +
            collectors.map { "collectors" to it } +
            maxHeapMb.map { "maxHeapMb" to it }

    return values.repeated().map { (key, value) -> "$key: $value is listed more than once" }
}

private fun Grid.sharedSpecs(): List<String> =
    specs().groupBy { it.key to it.spec }.values.filter { it.size > 1 }.map { same ->
        "${same.first().key}: ${same.joinToString(" and ") { "'${it.name}'" }} are names for the same spec"
    }

private fun Grid.specIssues(): List<String> =
    specs().flatMap { entry ->
        entry.spec?.validate().orEmpty().map { "${entry.key} '${entry.name}': spec.${it.path} ${it.message}" }
    }

private fun Grid.outOfRange(): List<String> {
    val counts = hostCounts() + exportIntervalMinutes.map { "exportIntervalMinutes" to it } + maxHeapMb.map { "maxHeapMb" to it }

    return buildList {
        addAll(counts.filter { (_, count) -> count <= 0 }.distinct().map { (key, count) -> "$key: $count is not greater than zero" })
        addAll(sampleFractions.filterNot { it > 0.0 && it <= 1.0 }.distinct().map { "sampleFractions: $it is not above 0 and at most 1" })
        addAll(seeds.filter { it < 0 }.distinct().map { "seeds: $it is less than zero" })

        if (pointTimeoutMinutes < 1) {
            add("pointTimeoutMinutes: $pointTimeoutMinutes is less than 1")
        }
        if (repeats < 1) {
            add("repeats: $repeats is less than 1")
        }
    }
}

private fun Grid.repeatedTraceNames(): List<String> {
    val alreadyReported = workloads.map { it.name }.repeated()
    val repeatedTraces = pointWorkloads().map { it.name }.repeated() - alreadyReported

    return repeatedTraces.map { "workloads: '$it' is the name of more than one trace" }
}

/** Names may hold the `-` that joins the parts of a point's id, so two points can get one id. */
private fun Grid.sharedPointNames(): List<String> {
    val distinctPoints = points().distinctBy { it.parts }
    val shared = distinctPoints.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys
    if (shared.isEmpty()) {
        return emptyList()
    }

    return listOf(
        "points: ${shared.size} name(s) stand for more than one point each, such as '${shared.first()}'; " +
            "rename an entry so that no two names run together",
    )
}

private fun Grid.names(): List<Pair<String, String>> = workloads.map { "workloads" to it.name } + specs().map { it.key to it.name }

private fun Grid.hostCounts(): List<Pair<String, Int>> =
    hosts.map { "hosts" to it } +
        workloads.flatMap { workload -> workload.hosts.orEmpty().map { "workloads '${workload.name}' hosts" to it } }

private fun Grid.specs(): List<NamedSpec> =
    allocationPolicies.map { NamedSpec("allocationPolicies", it.name, it.spec) } +
        failureModels.map { NamedSpec("failureModels", it.name, it.spec) } +
        checkpointModels.map { NamedSpec("checkpointModels", it.name, it.spec) }

private data class NamedSpec(
    val key: String,
    val name: String,
    val spec: Validatable?,
)

private fun <T> List<T>.repeated(): Set<T> = groupingBy { it }.eachCount().filterValues { it > 1 }.keys
