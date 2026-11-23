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

/** A grid with more points than this is taken for a slip in its file. */
const val MAX_POINTS = 100_000

private val SAFE_NAME = Regex("[A-Za-z0-9._-]+")

/** How the JSON decoder begins its message about a spec whose `type` it cannot match to a kind of spec. */
private const val NO_SUCH_TYPE = "Polymorphic serializer was not found"

/** What reading a grid file found. */
sealed interface GridReading {
    data class Read(val grid: Grid) : GridReading

    /** One line per reason the file is not a grid that can be measured. */
    data class Rejected(val problems: List<String>) : GridReading
}

/**
 * Reads a grid strictly: a key that the grid or one of its OpenDC specs does not have is a problem,
 * where the SDK's own reading would drop the key and run a default in its place.
 */
fun readGrid(file: Path): GridReading {
    val grid =
        try {
            Json.decodeFromString(Grid.serializer(), Files.readString(file))
        } catch (e: IOException) {
            return GridReading.Rejected(listOf("the file could not be read: $e"))
        } catch (e: RuntimeException) {
            // Nothing narrower catches a time such as "1 fortnight": the SDK's unit parser throws a bare RuntimeException
            return GridReading.Rejected(listOf(oneLine(e)))
        }

    val problems = grid.problems()
    return if (problems.isEmpty()) GridReading.Read(grid) else GridReading.Rejected(problems)
}

/**
 * The first line of what a decoder says holds the slip and its place in the file. Only for a spec
 * whose `type` is wrong or missing it holds no place, and the spec follows on the next line.
 */
private fun oneLine(e: RuntimeException): String {
    val lines = e.message?.lines() ?: return e.javaClass.simpleName
    val spec = lines.getOrNull(1)?.removePrefix("JSON input: ")

    if (lines.first().startsWith(NO_SUCH_TYPE) && spec != null) {
        return "a spec has an unknown or missing \"type\": $spec"
    }
    return lines.first()
}

/** Every reason the grid cannot be measured as it is written, each naming the key and the entry it is about. */
fun Grid.problems(): List<String> {
    val sources = workloadSources() + syntheticIssues()
    val written =
        emptyAxes() + hostlessWorkloads() + sources + unsafeNames() + repeatedNames() + repeatedValues() +
            sharedSpecs() + specIssues() + outOfRange()

    // The count is checked first, so that a product too large to hold is never built
    val count = pointCount()
    if (count > MAX_POINTS) {
        return written + "points: the grid has $count, more than the $MAX_POINTS it may have"
    }

    val traces = workloads.sumOf { it.traceCount() }
    if (traces > MAX_POINTS) {
        return written + "workloads: the synthetic properties make $traces traces, more than the $MAX_POINTS a grid may have"
    }

    // The traces of an entry whose source has a problem cannot be built
    if (sources.isNotEmpty()) {
        return written
    }

    return written + repeatedTraceNames() + sharedPointNames()
}

private fun Grid.emptyAxes(): List<String> =
    (mapOf("workloads" to workloads.size) + axisSizes()).filterValues { it == 0 }.keys.map { "$it: must not be empty" }

/** A workload's own list is never filled in from the grid's, so an empty one leaves it without hosts whatever the grid has. */
private fun Grid.hostlessWorkloads(): List<String> =
    workloads.filter { hostsOf(it).isEmpty() }.map { workload ->
        if (workload.hosts == null) {
            "workloads '${workload.name}': has no hosts, neither its own nor the grid's"
        } else {
            "workloads '${workload.name}' hosts: must not be empty"
        }
    }

/** A workload is either a stored trace or synthetic properties. */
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

/**
 * Two entries could make traces of one name, such as a stored trace named like a trace of a
 * synthetic entry. Two entries of one name are reported as such, and not again here.
 */
private fun Grid.repeatedTraceNames(): List<String> {
    val entries = workloads.map { it.name }.repeated()

    return (pointWorkloads().map { it.name }.repeated() - entries).map { "workloads: '$it' is the name of more than one trace" }
}

/** Names fill file names and CSV cells as they are. */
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

/** Two names for one spec would measure the same runs twice. */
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

/** A `-` joins the parts of a point name and may also be part of an entry's name, so two points can come out alike. */
private fun Grid.sharedPointNames(): List<String> {
    // A value or a name written twice yields the same parts twice, and is a problem of its own
    val shared = points().distinctBy { it.parts }.groupingBy { it.id }.eachCount().filterValues { it > 1 }.keys
    if (shared.isEmpty()) {
        return emptyList()
    }

    return listOf(
        "points: ${shared.size} name(s) stand for more than one point each, such as '${shared.first()}'; " +
            "rename an entry so that no two names run together",
    )
}

/** Every name of the four axes whose entries have one, with the key of its axis. */
private fun Grid.names(): List<Pair<String, String>> = workloads.map { "workloads" to it.name } + specs().map { it.key to it.name }

/** Every host count: the grid's under `hosts`, and a workload's own under that workload. */
private fun Grid.hostCounts(): List<Pair<String, Int>> =
    hosts.map { "hosts" to it } +
        workloads.flatMap { workload -> workload.hosts.orEmpty().map { "workloads '${workload.name}' hosts" to it } }

/** One entry of an axis that holds OpenDC specs, with the key of its axis. */
private data class NamedSpec(
    val key: String,
    val name: String,
    val spec: Validatable?,
)

private fun Grid.specs(): List<NamedSpec> =
    allocationPolicies.map { NamedSpec("allocationPolicies", it.name, it.spec) } +
        failureModels.map { NamedSpec("failureModels", it.name, it.spec) } +
        checkpointModels.map { NamedSpec("checkpointModels", it.name, it.spec) }

private fun <T> List<T>.repeated(): Set<T> = groupingBy { it }.eachCount().filterValues { it > 1 }.keys
