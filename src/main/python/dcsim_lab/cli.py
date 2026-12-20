from __future__ import annotations

import argparse
import os
import sys
import tempfile
from dataclasses import replace
from pathlib import Path

from . import das5, experiments, style
from .bench import HOME_VARIABLE, Bench
from .experiments import Dispatch, Part
from .figures import catalogue
from .results import GRID_FILE, Store
from .study import HeapStudy

RESULTS_VARIABLE = "DCSIM_RESULTS"
TRACES_VARIABLE = "DCSIM_TRACES"
OPENDC2_SUFFIX = "-opendc2"

DAS5_STEPS = {
    "run": "upload dcsim-bench, the grid and its traces, submit the points without a result, wait, and collect",
    "submit": "upload and submit, then return",
    "status": "say how many points have a result and how many are queued",
    "collect": "bring the results that are not here yet",
    "cancel": "cancel the queued and the running jobs of an experiment",
    "throttle": "let --throttle tasks of the queued and the running jobs run at once",
    "check": "test the login and what a run needs on the cluster; submits nothing",
}


def main(argv: list[str] | None = None) -> int:
    args = parser().parse_args(argv)

    try:
        return args.run(args)
    except ValueError as refused:
        print(refused, file=sys.stderr)
        return 1


def parser() -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(
        prog="dcsim-lab",
        description=(
            "Run the experiments of dcsim-bench, on this machine, on DAS-5 or on an OpenDC server, and draw what they measured."
        ),
    )
    commands = root.add_subparsers(dest="command", required=True, metavar="<command>")

    command = commands.add_parser("experiments", help="list the experiments and their parts, with the results that exist")
    places(command)
    command.set_defaults(run=list_experiments)

    command = commands.add_parser("grid", help="print the grid file of one part of an experiment")
    command.add_argument("part", help="the name of a part, or of an experiment that has one part")
    command.set_defaults(run=print_grid)

    command = commands.add_parser("plan", help="let dcsim-bench check the grids of an experiment and list their points")
    named_experiments(command)
    places(command)
    command.set_defaults(run=plan)

    command = commands.add_parser(
        "run",
        help="measure an experiment on this machine",
        description=(
            "Measure the points of an experiment that have no result yet. "
            "Each part of the experiment has a directory out-<part> in the results root."
        ),
    )
    named_experiments(command)
    places(command)
    what_a_run_measures(command)
    command.add_argument("--only", metavar="POINT,POINT", help="measure only the points with these names")
    command.add_argument("--max-points", type=int, metavar="N", help="stop after this many runs")
    command.set_defaults(run=run_here)

    command = commands.add_parser(
        "das5",
        help="measure an experiment on DAS-5",
        description=(
            "Measure an experiment on DAS-5, as SLURM job arrays of one point per task. Every step can be done again: "
            "a point with a result is not measured twice, and a queued point is waited for. The steps: "
            + " ".join(f"`{step}`: {does}." for step, does in DAS5_STEPS.items())
        ),
    )
    command.add_argument("step", choices=DAS5_STEPS, metavar="<step>", help=", ".join(DAS5_STEPS))
    command.add_argument("experiment", nargs="*", help="the names of experiments, or of their parts")
    places(command)
    the_cluster(command)
    the_jobs(command)
    what_a_run_measures(command)
    command.set_defaults(run=on_das5)

    command = commands.add_parser(
        "dispatch",
        help="run an experiment on an OpenDC server",
        description=(
            "Send an experiment to an OpenDC server, wait until it has ended, and write how the server estimated, packed "
            "and retried its runs into out-<part> in the results root. The token of your account is read from "
            "$OPENDC_TOKEN. With a project that holds the experiment already, nothing is sent again."
        ),
    )
    named_experiments(command)
    places(command)
    the_server(command)
    command.set_defaults(run=dispatch)

    command = commands.add_parser(
        "figures",
        help="draw the figures of experiments",
        description=(
            "Draw the figures of each experiment into figures/<experiment> in the results root. "
            "A figure whose parts have no results yet is skipped. "
            "A name is an experiment, or <experiment>/<figure> for one figure."
        ),
    )
    command.add_argument("name", nargs="*", help="what to draw (default: the figures of every experiment)")
    places(command)
    file_formats(command)
    command.set_defaults(run=draw_figures)

    return root


def list_experiments(args) -> int:
    store = Store(args.results)

    for experiment in experiments.ALL:
        figures = ", ".join(figure.NAME for figure in catalogue.OF_EXPERIMENT.get(experiment.name, ()))

        print(f"{experiment.name}: {experiment.question}")
        print(f"    Figures: {figures or 'none'}.")

        for part in experiment.parts:
            runs = store.runs(part.name)
            results = f"{runs} run(s) in {store.directory(part.name)}" if runs else "no results"

            print(f"    {part.name}: {part.command.kind}, {results}")
            print(f"        {part.question}")
            if part.on_das5:
                print(f"        On DAS-5: {part.on_das5}.")

    return 0


def print_grid(args) -> int:
    parts = experiments.parts_named(args.part)
    if len(parts) > 1:
        raise ValueError(f"{args.part} has {len(parts)} parts. Name one of them: {', '.join(part.name for part in parts)}.")

    print(parts[0].grid.text(), end="")
    return 0


def plan(args) -> int:
    bench = Bench.find(args.bench_home)

    for part in selected(args):
        with tempfile.TemporaryDirectory() as directory:
            grid = part.grid.write(Path(directory) / GRID_FILE)
            print(bench.plan(grid, args.traces).text, end="")

    return 0


def run_here(args) -> int:
    bench, store = Bench.find(args.bench_home), Store(args.results)
    selection = [*(["--only", args.only] if args.only else []), *(["--max-points", str(args.max_points)] if args.max_points else [])]

    exit_codes = [
        bench.run(part, args.traces, store.directory(part.name), [*selection, *tool_flags(args)])
        for part in measured_by_the_tool(args)
    ]
    return max(exit_codes)


def on_das5(args) -> int:
    cluster = das5.Cluster.reached(args.host, args.user, args.root, args.here)
    store = Store(args.results)

    named_options = {"--partition": args.partition, "--exclude": args.exclude, "--begin": args.begin}
    sbatch_options = [f"{option}={value}" for option, value in named_options.items() if value] + args.sbatch_arg
    jobs = das5.Jobs(args.time, args.throttle or None, sbatch_options, args.points, args.poll)

    steps = {
        "run": lambda campaign: campaign.run(Bench.find(args.bench_home), args.traces),
        "submit": lambda campaign: campaign.submit(Bench.find(args.bench_home), args.traces),
        "status": das5.Campaign.status,
        "collect": das5.Campaign.collect,
        "cancel": das5.Campaign.cancel,
        "throttle": lambda campaign: campaign.throttle(args.throttle),
    }

    try:
        if args.step == "check":
            return 0 if cluster.check() else 1

        campaigns = [
            das5.Campaign(part, cluster, store.directory(part.name), jobs, tool_flags(args))
            for part in measured_by_the_tool(args)
        ]
        complete = [steps[args.step](campaign) is not False for campaign in campaigns]

        return 0 if all(complete) else 1
    finally:
        cluster.remote.close()


def dispatch(args) -> int:
    bench, store = Bench.find(args.bench_home), Store(args.results)
    exit_codes = []

    for part in run_by_a_server(args):
        server = ["--api-url", args.api_url, "--project", args.project or part.name]
        exit_codes.append(
            bench.run(part, args.traces, store.directory(part.name), [*server, *(["--dry-run"] if args.dry_run else [])])
        )

    return max(exit_codes)


def draw_figures(args) -> int:
    formats = args.format or style.DEFAULT_FORMATS
    style.require_latex(formats)

    study = HeapStudy(Store(args.results), args.traces)
    every_experiment = [experiment.name for experiment in experiments.ALL]

    drawn = [catalogue.draw_named(study, name, formats) for name in args.name or every_experiment]
    return 0 if all(drawn) else 1


def selected(args) -> list[Part]:
    if not args.experiment:
        raise ValueError("Name an experiment. `dcsim-lab experiments` lists them.")

    chosen = [part for name in args.experiment for part in experiments.parts_named(name)]

    timeout = getattr(args, "point_timeout_minutes", None)
    if timeout:
        chosen = [replace(part, grid=replace(part.grid, point_timeout_minutes=timeout)) for part in chosen]

    if getattr(args, "opendc2", False):
        chosen = [replace(part, name=f"{part.name}{OPENDC2_SUFFIX}") for part in chosen]

    return chosen


def measured_by_the_tool(args) -> list[Part]:
    chosen = selected(args)

    for name in args.experiment:
        if all(isinstance(part.command, Dispatch) for part in experiments.parts_named(name)):
            raise ValueError(f"{name} runs on an OpenDC server. Use `dcsim-lab dispatch {name} --api-url <server>`.")

    return [part for part in chosen if not isinstance(part.command, Dispatch)]


def run_by_a_server(args) -> list[Part]:
    chosen = selected(args)

    for name in args.experiment:
        if not any(isinstance(part.command, Dispatch) for part in experiments.parts_named(name)):
            raise ValueError(
                f"{name} is measured by dcsim-bench itself. Use `dcsim-lab run {name}` or `dcsim-lab das5 run {name}`."
            )

    return [part for part in chosen if isinstance(part.command, Dispatch)]


def tool_flags(args) -> list[str]:
    flags = {"--histogram": args.histogram, "--keep-recordings": args.keep_recordings, "--opendc2": args.opendc2}
    return [flag for flag, given in flags.items() if given]


def named_experiments(command) -> None:
    command.add_argument(
        "experiment", nargs="+", help="the names of experiments, or of their parts, as `dcsim-lab experiments` lists them"
    )


def places(command) -> None:
    group = command.add_argument_group("where things are")
    group.add_argument(
        "--results",
        type=Path,
        default=Path(os.environ.get(RESULTS_VARIABLE, "build")),
        metavar="DIR",
        help=f"the results root, with one directory out-<part> each (default: ${RESULTS_VARIABLE}, else build)",
    )
    group.add_argument(
        "--traces",
        type=Path,
        default=Path(os.environ.get(TRACES_VARIABLE, ".")),
        metavar="DIR",
        help=f"the directory that the trace paths of a grid are relative to (default: ${TRACES_VARIABLE}, else .)",
    )
    group.add_argument(
        "--bench-home",
        type=Path,
        metavar="DIR",
        help=f"an installed dcsim-bench (default: ${HOME_VARIABLE}, else build/install/dcsim-bench)",
    )


def what_a_run_measures(command) -> None:
    group = command.add_argument_group("what a run measures")
    group.add_argument("--histogram", action="store_true", help="also record which classes fill the heap")
    group.add_argument("--keep-recordings", action="store_true", help="keep the Flight Recorder file of each run")
    group.add_argument("--opendc2", action="store_true", help="simulate on OpenDC 2; the results are in out-<name>-opendc2")


def the_server(command) -> None:
    group = command.add_argument_group("the server")
    group.add_argument("--api-url", required=True, metavar="URL", help="the address of the server, such as https://app.opendc.cc")
    group.add_argument(
        "--project", metavar="NAME", help="the project to run in, one for each campaign (default: the name of the experiment)"
    )
    group.add_argument("--dry-run", action="store_true", help="list the experiments that the server would get, and send nothing")


def the_cluster(command) -> None:
    group = command.add_argument_group("the cluster")
    group.add_argument(
        "--host",
        help=f"the head node, or its alias in ~/.ssh/config (default: ${das5.HOST_VARIABLE}, else {das5.DEFAULT_HOST})",
    )
    group.add_argument(
        "--user", help=f"your user there (default: ${das5.USER_VARIABLE}, else that of ~/.ssh/config, else yours here)"
    )
    group.add_argument(
        "--root",
        metavar="DIR",
        help=f"where dcsim-lab keeps its files there (default: ${das5.ROOT_VARIABLE}, else /var/scratch/<user>/dcsim-lab)",
    )
    group.add_argument("--here", action="store_true", help="this machine is the head node: no SSH")


def the_jobs(command) -> None:
    group = command.add_argument_group("the jobs, as sbatch takes them")
    group.add_argument(
        "--time",
        metavar="HH:MM:SS",
        help="the time limit of a job (default: 40 minutes for a search, else ten minutes above the limit of a run)",
    )
    group.add_argument(
        "--throttle", type=int, default=das5.TASKS_AT_ONCE, metavar="N", help="tasks that run at once; 0 for no limit"
    )
    group.add_argument("--partition", help="the partition to submit to")
    group.add_argument("--exclude", metavar="NODE,NODE", help="nodes that take no task")
    group.add_argument("--begin", metavar="TIME", help="when the jobs may start, such as 20:00")
    group.add_argument(
        "--sbatch-arg",
        action="append",
        default=[],
        metavar="OPTION",
        help="any other option of sbatch, written as --sbatch-arg=--mem=60G; may be repeated",
    )
    group.add_argument("--points", metavar="N-M", help="only these points of the plan, counted from 1, such as 1-50 or 3,7")
    group.add_argument(
        "--point-timeout-minutes", type=int, metavar="N", help="the time limit of a run, in place of that of the grid"
    )
    group.add_argument(
        "--poll", type=float, default=das5.POLL_SECONDS, metavar="SECONDS", help="how often `run` reads the queue"
    )


def file_formats(command) -> None:
    command.add_argument(
        "--format",
        action="append",
        choices=style.FORMATS,
        help="a file format of the figures; may be repeated (default: pdf and png). pgf needs pdflatex.",
    )
