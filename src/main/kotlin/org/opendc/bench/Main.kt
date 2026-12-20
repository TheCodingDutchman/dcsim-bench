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

package org.opendc.bench

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ParameterHolder
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.groups.OptionGroup
import com.github.ajalt.clikt.parameters.groups.provideDelegate
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.defaultLazy
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.options.split
import com.github.ajalt.clikt.parameters.options.switch
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.path
import com.github.ajalt.clikt.parameters.types.restrictTo
import org.opendc.bench.experiments.MAX_TOLERANCE_MB
import org.opendc.bench.experiments.dispatch.ApiFailure
import org.opendc.bench.experiments.dispatch.Credentials
import org.opendc.bench.experiments.dispatch.DispatchJob
import org.opendc.bench.experiments.dispatch.DispatchRecords
import org.opendc.bench.experiments.dispatch.OpendcApi
import org.opendc.bench.experiments.dispatch.PlannedExperiment
import org.opendc.bench.experiments.dispatch.dispatch
import org.opendc.bench.experiments.searchIdealMemory
import org.opendc.bench.grid.readUsableGrid
import org.opendc.bench.grid.shippedPrediction
import org.opendc.bench.launch.OutputTables
import org.opendc.bench.launch.Recordings
import org.opendc.bench.launch.RunSettings
import org.opendc.bench.launch.requireLibrariesOf
import org.opendc.bench.opendc2.requireRunsOnOpendc2
import org.opendc.bench.report.OutputFiles
import org.opendc.bench.report.WorkloadTable
import org.opendc.bench.run.Simulator
import org.opendc.bench.synthetic.writeTrace
import org.opendc.bench.trace.TraceReading
import org.opendc.bench.trace.inspectTrace
import java.io.IOException
import java.nio.file.Path
import java.time.Duration

fun main(args: Array<String>) =
    BenchCommand().subcommands(
        PlanCommand(),
        InspectCommand(),
        WorkloadsCommand(),
        GenerateCommand(),
        MeasureCommand(),
        RecordingsCommand(),
        ExperimentsCommand().subcommands(
            FindMinMemoryCommand(),
            DispatchCommand(),
        ),
    ).main(args)

class BenchCommand : CliktCommand(name = "dcsim-bench") {
    override fun help(context: Context): String = "Measure what OpenDC simulations cost over a grid of traces and settings."

    override fun run() = Unit
}

class PlanCommand : CheckingCommand(name = "plan") {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val traces by option("--traces").path(mustExist = true, canBeFile = false).default(Path.of(""))

    override fun help(context: Context): String = "List the points a grid expands to, with what each trace holds, and run nothing."

    override fun run() {
        val grid = plainly { readUsableGrid(gridFile) }
        val workloads = grid.pointWorkloads()
        val shapes = plainly { shapesOf(workloads, traces) }

        for (workload in workloads) {
            val generated = if (workload.synthetic != null) ", generated" else ""
            echo("${workload.name}: ${shapes.getValue(workload.name).describe()}$generated")
        }

        // The DAS-5 job script takes the lines that hold " heap " for the points, so no other line may hold it
        val points = grid.points()
        for (point in points) {
            val predicted = shippedPrediction(point, shapes.getValue(point.workload.name))
            echo(
                "${point.id}  heap ${point.maxHeapMb} MB" +
                    "  shipped model says ${"%.0f".format(predicted.cpuSeconds)} s and ${"%.0f".format(predicted.peakMemoryMb)} MB",
            )
        }

        echo(grid.describeProduct())
        echo("${points.size} points, ${grid.repeats} repeat(s) each")
    }
}

class InspectCommand : CliktCommand(name = "inspect") {
    private val dirs by argument().path(mustExist = true, canBeFile = false).multiple(required = true)

    override fun help(context: Context): String = "Print the rows and span of trace directories from their parquet footers."

    override fun run() {
        for (dir in dirs) {
            echo(
                when (val reading = inspectTrace(dir)) {
                    is TraceReading.Readable -> "$dir: ${reading.shape.describe()}"
                    is TraceReading.Missing -> "$dir: no ${reading.table} table"
                    is TraceReading.Unreadable -> "$dir: the ${reading.table} table could not be read: ${reading.message}"
                },
            )
        }
    }
}

class WorkloadsCommand : CheckingCommand(name = "workloads") {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val traces by option("--traces").path(mustExist = true, canBeFile = false).default(Path.of(""))

    override fun help(context: Context): String = "Print one CSV row per trace of a grid, with its properties, to join to the results."

    override fun run() {
        val workloads = plainly { readUsableGrid(gridFile) }.pointWorkloads()
        val shapes = plainly { shapesOf(workloads, traces) }

        echo(WorkloadTable.HEADER)
        for (workload in workloads) {
            echo(WorkloadTable.row(workload, shapes.getValue(workload.name)))
        }
    }
}

class GenerateCommand : CheckingCommand(name = "generate") {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val out by option("--out").path(canBeFile = false).required()
    private val only by option("--only", help = "the names of the traces to generate").split(",").default(emptyList())

    override fun help(context: Context): String = "Write the synthetic traces of a grid, one directory each, as measure generates them."

    override fun run() {
        val traces = plainly { readUsableGrid(gridFile) }.pointWorkloads().mapNotNull { it.synthetic }

        val unknown = only.toSet() - traces.map { it.name }.toSet()
        if (unknown.isNotEmpty()) {
            throw CliktError("--only names ${unknown.size} trace(s) the grid does not generate: ${unknown.joinToString()}")
        }

        val chosen = traces.filter { only.isEmpty() || it.name in only }.distinctBy { it.filesName }
        for (trace in chosen) {
            writeTrace(trace, out.resolve(trace.filesName))
            echo("${trace.filesName}: ${trace.shape.describe()}")
        }
    }
}

class MeasureCommand : CheckingCommand(name = "measure") {
    private val options by MeasureOptions()

    override fun help(context: Context): String = "Run every point of a grid the output does not hold yet, one JVM each."

    override fun run() {
        val job = plainly { options.job() }

        val written = measure(job)
        echo("$written row(s) written under ${job.out}")
    }
}

class RecordingsCommand : CheckingCommand(name = "recordings") {
    private val recordings by argument(help = "the recordings directory a measure run kept").path(mustExist = true, canBeFile = false)
    private val out by option("--out").path(canBeFile = false).required()
    private val simulator by simulatorSwitch(help = "the recordings are of runs on OpenDC 2")

    override fun help(context: Context): String = "Re-read kept recordings and rewrite the components and histogram files they yield."

    override fun run() {
        plainly { OutputFiles.requireTakesRunsOn(out, simulator) }

        val rewritten = OutputFiles.rewriteFromRecordings(recordings, out, simulator)
        echo("$rewritten recording(s) re-read into $out")
    }
}

class ExperimentsCommand : CliktCommand(name = "experiments") {
    override fun help(context: Context): String = "Run a bundled experiment."

    override fun run() = Unit
}

class FindMinMemoryCommand : CheckingCommand(name = "find-min-memory") {
    private val options by MeasureOptions()
    private val increaseAfterFound by option(
        "--increase-after",
        help = "after finding the minimum, raise the heap in steps to see what it does to the run time",
    ).flag()
    private val toleranceMb by option(
        "--tolerance-mb",
        help = "stop once the heap that failed and the heap that finished are less than this many MiB apart",
    ).int().restrictTo(1..MAX_TOLERANCE_MB).default(MAX_TOLERANCE_MB)

    override fun help(context: Context): String = "Search for the minimum memory allocation for each grid point."

    override fun run() {
        val job = plainly { options.job() }

        val written = searchIdealMemory(job, increaseAfterFound, toleranceMb)
        echo("$written row(s) written under ${job.out}")
    }
}

class DispatchCommand : CheckingCommand(name = "dispatch") {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val traces by option("--traces").path(mustExist = true, canBeFile = false).default(Path.of(""))
    private val apiUrl by option("--api-url", help = "the address of the OpenDC server").required()
    private val token by option(
        "--token",
        envvar = "OPENDC_TOKEN",
        help = "a personal access token; a server that signs nobody in needs none",
    )
    private val project by option(
        "--project",
        help = "the project to run in; one that holds some of the experiments resumes them",
    ).required()
    private val out by option("--out").path(canBeFile = false).required()
    private val work by option("--work", help = "where synthetic traces are generated before they are uploaded").path(canBeFile = false)
        .defaultLazy { out.resolve("work") }
    private val pollSeconds by option("--poll-seconds", help = "how often to ask the server how the experiments stand").int()
        .restrictTo(1..MAX_POLL_SECONDS).default(DEFAULT_POLL_SECONDS)
    private val maxExperiments by option("--max-experiments").int().restrictTo(min = 1).default(Int.MAX_VALUE)
    private val dryRun by option("--dry-run", help = "list the experiments and send nothing").flag()

    override fun help(context: Context): String =
        "Run every point of a grid on an OpenDC server, and record how the server estimated, packed and retried each run."

    override fun run() {
        val grid = plainly { readUsableGrid(gridFile) }
        plainly { requireReadable(grid.pointWorkloads(), traces) }

        val experiments = plainly { PlannedExperiment.plan(grid) }.take(maxExperiments)
        if (dryRun) {
            for (experiment in experiments) {
                echo("${experiment.name}: ${experiment.points.size} runs of ${experiment.traces.size} trace(s)")
            }
            echo("${experiments.size} experiment(s) with ${experiments.sumOf { it.points.size }} runs")
            return
        }

        val api = OpendcApi(apiUrl, token?.let { Credentials.Bearer(it) } ?: Credentials.Anonymous)
        val job = DispatchJob(experiments, api, project, traces, out, work, Duration.ofSeconds(pollSeconds.toLong()))

        val records = dispatchPlainly(job)
        records.summary().forEach(::echo)
    }

    private fun dispatchPlainly(job: DispatchJob): DispatchRecords =
        try {
            dispatch(job)
        } catch (e: IllegalArgumentException) {
            throw CliktError(e.message)
        } catch (e: ApiFailure) {
            throw CliktError("The server refused a request: ${e.message}")
        } catch (e: IOException) {
            throw CliktError("The server at $apiUrl could not be reached: ${e.message}")
        }

    private companion object {
        const val DEFAULT_POLL_SECONDS = 5
        const val MAX_POLL_SECONDS = 3600
    }
}

/** A command that checks its input before it runs anything, and ends with the message of a failed check rather than a stack trace. */
abstract class CheckingCommand(name: String) : CliktCommand(name = name) {
    protected fun <T> plainly(check: () -> T): T =
        try {
            check()
        } catch (e: IllegalArgumentException) {
            throw CliktError(e.message)
        } catch (e: IllegalStateException) {
            throw CliktError(e.message)
        }
}

private class MeasureOptions : OptionGroup() {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val out by option("--out").path(canBeFile = false).required()
    private val work by option("--work", help = "where a point runs; node-local storage on a cluster").path(canBeFile = false)
        .defaultLazy { out.resolve("work") }
    private val traces by option("--traces").path(mustExist = true, canBeFile = false).default(Path.of(""))
    private val only by option("--only").split(",").default(emptyList())
    private val histogram by option("--histogram").flag()
    private val keepRecordings by option("--keep-recordings", help = "copy each run's recording to <out>/recordings").flag()
    private val keepOutput by option("--keep-output", help = "copy the tables that each run wrote to <out>/output").flag()
    private val maxPoints by option("--max-points").int().default(Int.MAX_VALUE)
    private val simulator by simulatorSwitch(help = "simulate the points on OpenDC 2 in place of OpenDC 3")

    /** @throws IllegalArgumentException or IllegalStateException when the options name a job that cannot run. */
    fun job(): MeasureJob {
        val grid = readUsableGrid(gridFile)
        if (simulator == Simulator.OPENDC2) {
            requireRunsOnOpendc2(grid, gridFile)
        }
        requireLibrariesOf(simulator)

        val unknown = only.toSet() - grid.points().map { it.id }.toSet()
        require(unknown.isEmpty()) { "--only names ${unknown.size} point(s) the grid does not have: ${unknown.joinToString()}" }

        requireReadable(grid.pointWorkloads(), traces)
        OutputFiles.requireTakesRunsOn(out, simulator)

        return MeasureJob(
            grid = grid,
            tracesRoot = traces,
            out = out,
            work = work,
            settings =
                RunSettings(
                    timeout = Duration.ofMinutes(grid.pointTimeoutMinutes.toLong()),
                    histogram = histogram,
                    recordings = if (keepRecordings) Recordings.Keep(out.resolve("recordings")) else Recordings.Discard,
                    simulator = simulator,
                    outputTables = if (keepOutput) OutputTables.Keep(out.resolve("output")) else OutputTables.Discard,
                ),
            only = only.toSet(),
            maxPoints = maxPoints,
        )
    }
}

private fun ParameterHolder.simulatorSwitch(help: String) =
    option(help = help).switch("--opendc2" to Simulator.OPENDC2).default(Simulator.OPENDC3)
