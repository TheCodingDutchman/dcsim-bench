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
import org.opendc.bench.experiments.dispatch.OpendcApi
import org.opendc.bench.experiments.dispatch.PlannedExperiment
import org.opendc.bench.experiments.dispatch.dispatch
import org.opendc.bench.experiments.searchIdealMemory
import org.opendc.bench.grid.Grid
import org.opendc.bench.grid.GridReading
import org.opendc.bench.grid.PointWorkload
import org.opendc.bench.grid.readGrid
import org.opendc.bench.grid.shippedPrediction
import org.opendc.bench.launch.Recordings
import org.opendc.bench.launch.RunSettings
import org.opendc.bench.launch.classpathOf
import org.opendc.bench.opendc2.opendc2Problems
import org.opendc.bench.report.OutputFiles
import org.opendc.bench.run.Simulator
import org.opendc.bench.synthetic.writeTrace
import org.opendc.bench.trace.TraceReading
import org.opendc.bench.trace.TraceShape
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

class PlanCommand : CliktCommand(name = "plan") {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val traces by option("--traces").path(mustExist = true, canBeFile = false).default(Path.of(""))

    override fun help(context: Context): String = "List the points a grid expands to, with what each trace holds, and run nothing."

    override fun run() {
        val grid = usableGrid(gridFile)
        val workloads = grid.pointWorkloads()
        val shapes = shapesOf(workloads, traces)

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
                    "  shipped model says ${predicted.cpuSeconds.format()} s and ${predicted.peakMemoryMb.format()} MB",
            )
        }

        echo(grid.product())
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

class WorkloadsCommand : CliktCommand(name = "workloads") {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val traces by option("--traces").path(mustExist = true, canBeFile = false).default(Path.of(""))

    override fun help(context: Context): String = "Print one CSV row per trace of a grid, with its properties, to join to the results."

    override fun run() {
        val workloads = usableGrid(gridFile).pointWorkloads()
        val shapes = shapesOf(workloads, traces)

        echo(WORKLOAD_COLUMNS.joinToString(","))
        for (workload in workloads) {
            echo(workloadRow(workload, shapes.getValue(workload.name)).joinToString(","))
        }
    }
}

class GenerateCommand : CliktCommand(name = "generate") {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val out by option("--out").path(canBeFile = false).required()
    private val only by option("--only", help = "the names of the traces to generate").split(",").default(emptyList())

    override fun help(context: Context): String = "Write the synthetic traces of a grid, one directory each, as measure generates them."

    override fun run() {
        val traces = usableGrid(gridFile).pointWorkloads().mapNotNull { it.synthetic }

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

class MeasureCommand : CliktCommand(name = "measure") {
    private val options by MeasureOptions()

    override fun help(context: Context): String = "Run every point of a grid the output does not hold yet, one JVM each."

    override fun run() {
        val job = options.job()

        val written = measure(job)
        echo("$written row(s) written under ${job.out}")
    }
}

class RecordingsCommand : CliktCommand(name = "recordings") {
    private val recordings by argument(help = "the recordings directory a measure run kept").path(mustExist = true, canBeFile = false)
    private val out by option("--out").path(canBeFile = false).required()
    private val simulator by simulatorSwitch(help = "the recordings are of runs on OpenDC 2")

    override fun help(context: Context): String = "Re-read kept recordings and rewrite the components and histogram files they yield."

    override fun run() {
        requireOutputOf(simulator, out)

        val rewritten = OutputFiles.rewriteFromRecordings(recordings, out, simulator)
        echo("$rewritten recording(s) re-read into $out")
    }
}

class ExperimentsCommand : CliktCommand(name = "experiments") {
    override fun help(context: Context): String = "Run a bundled experiment."

    override fun run() = Unit
}

class FindMinMemoryCommand : CliktCommand(name = "find-min-memory") {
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
        val job = options.job()

        val written = searchIdealMemory(job, increaseAfterFound, toleranceMb)
        echo("$written row(s) written under ${job.out}")
    }
}

class DispatchCommand : CliktCommand(name = "dispatch") {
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
        val grid = usableGrid(gridFile)
        requireReadable(grid.pointWorkloads(), traces)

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

        val records = plainly { dispatch(job) }
        records.summary().forEach(::echo)
    }

    private fun <T> plainly(block: () -> T): T =
        try {
            block()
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

private class MeasureOptions : OptionGroup() {
    private val gridFile by option("--grid").path(mustExist = true, canBeDir = false).required()
    private val out by option("--out").path(canBeFile = false).required()
    private val work by option("--work", help = "where a point runs; node-local storage on a cluster").path(canBeFile = false)
        .defaultLazy { out.resolve("work") }
    private val traces by option("--traces").path(mustExist = true, canBeFile = false).default(Path.of(""))
    private val only by option("--only").split(",").default(emptyList())
    private val histogram by option("--histogram").flag()
    private val keepRecordings by option("--keep-recordings", help = "copy each run's recording to <out>/recordings").flag()
    private val maxPoints by option("--max-points").int().default(Int.MAX_VALUE)
    private val simulator by simulatorSwitch(help = "simulate the points on OpenDC 2 in place of OpenDC 3")

    fun job(): MeasureJob {
        val grid = usableGrid(gridFile)
        if (simulator == Simulator.OPENDC2) {
            requireRunsOnOpendc2(grid, gridFile)
            requireLibrariesOfOpendc2()
        }

        val unknown = only.toSet() - grid.points().map { it.id }.toSet()
        if (unknown.isNotEmpty()) {
            throw CliktError("--only names ${unknown.size} point(s) the grid does not have: ${unknown.joinToString()}")
        }

        requireReadable(grid.pointWorkloads(), traces)
        requireOutputOf(simulator, out)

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
                ),
            only = only.toSet(),
            maxPoints = maxPoints,
        )
    }
}

private fun usableGrid(file: Path): Grid =
    when (val reading = readGrid(file)) {
        is GridReading.Read -> reading.grid
        is GridReading.Rejected ->
            throw CliktError("$file is not a grid that can be measured:\n" + reading.problems.joinToString("\n") { "  $it" })
    }

private fun requireRunsOnOpendc2(
    grid: Grid,
    file: Path,
) {
    val problems = opendc2Problems(grid)
    if (problems.isNotEmpty()) {
        throw CliktError("$file is not a grid that can be measured on OpenDC 2:\n" + problems.joinToString("\n") { "  $it" })
    }
}

private fun requireLibrariesOfOpendc2() {
    try {
        classpathOf(Simulator.OPENDC2)
    } catch (e: IllegalStateException) {
        throw CliktError(e.message)
    }
}

private fun ParameterHolder.simulatorSwitch(help: String) =
    option(help = help).switch("--opendc2" to Simulator.OPENDC2).default(Simulator.OPENDC3)

private fun requireOutputOf(
    simulator: Simulator,
    out: Path,
) {
    val held =
        try {
            OutputFiles.simulatorOf(out)
        } catch (e: IllegalArgumentException) {
            throw CliktError(e.message)
        }

    if (held != null && held != simulator) {
        val change = if (held == Simulator.OPENDC2) "add" else "leave out"
        throw CliktError("$out is an output directory for runs on ${held.title}. To write to it, $change --opendc2.")
    }
}

private fun Grid.product(): String {
    val pairs = workloadHostPairs()
    val others = axisSizes().filterValues { it > 1 }.entries.joinToString("") { (key, size) -> " x $size $key" }

    return "$pairs workload-host ${if (pairs == 1L) "pair" else "pairs"}$others"
}

private fun shapesOf(
    workloads: List<PointWorkload>,
    root: Path,
): Map<String, TraceShape> =
    when (val inventory = inventory(workloads, root)) {
        is Inventory.Complete -> inventory.shapes
        is Inventory.Broken -> throw CliktError(describe(inventory))
    }

private fun requireReadable(
    workloads: List<PointWorkload>,
    root: Path,
) {
    shapesOf(workloads, root)
}

private fun TraceShape.describe(): String = "$tasks tasks, $fragments fragments, ${spanSeconds.format()} s of simulated time"

private val WORKLOAD_COLUMNS =
    listOf(
        "trace", "generated", "loader", "tasks", "fragments", "span_s", "task_seconds", "task_minutes", "tasks_at_once",
        "cores", "steady", "staggered", "gpu",
    )

private fun workloadRow(
    workload: PointWorkload,
    shape: TraceShape,
): List<String> {
    val trace = workload.synthetic
    val known =
        listOf(
            workload.name,
            (trace != null).toString(),
            if (workload.efficient) "efficient-trace" else "trace",
            shape.tasks.toString(),
            shape.fragments.toString(),
            shape.spanSeconds.toString(),
        )

    if (trace == null) {
        return known + List(WORKLOAD_COLUMNS.size - known.size) { "" }
    }

    return known +
        listOf(trace.taskSeconds, trace.taskMinutes, trace.tasksAtOnce, trace.cores, trace.steady, trace.staggered, trace.gpu)
            .map { it.toString() }
}

private fun Double.format(): String = "%.0f".format(this)
