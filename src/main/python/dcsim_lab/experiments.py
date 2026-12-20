from __future__ import annotations

import re
from collections.abc import Sequence
from dataclasses import dataclass, replace
from typing import ClassVar

from .grid import FailureModel, Grid, Tables, Workload
from .prefabs import BETWEEN_FAILURES

REPLAY_SUFFIX = "-replay"
REPLAY_HEAP_MB = 8192
REPLAY_TIMEOUT_MINUTES = 30
REPLAY_EXPORT_MINUTES = 5

SEARCH_ROW = re.compile(r"(?P<settings>.+)-x\d+m-(?P<repeat>\d+)")
HEAP_PART = re.compile(r"-x\d+m$")


@dataclass(frozen=True)
class Measure:
    keep_output: bool = False
    kind: ClassVar[str] = "measure"

    def arguments(self) -> list[str]:
        return ["measure", *(["--keep-output"] if self.keep_output else [])]

    def finished(self, points: list[str], repeats: int, rows: set[str]) -> set[str]:
        return {point for point in points if all(f"{point}-{repeat}" in rows for repeat in range(1, repeats + 1))}


@dataclass(frozen=True)
class FindMinMemory:
    tolerance_mb: int | None = None
    increase_after: bool = False
    kind: ClassVar[str] = "search"

    def arguments(self) -> list[str]:
        tolerance = ["--tolerance-mb", str(self.tolerance_mb)] if self.tolerance_mb else []
        return ["experiments", "find-min-memory", *tolerance, *(["--increase-after"] if self.increase_after else [])]

    def finished(self, points: list[str], repeats: int, rows: set[str]) -> set[str]:
        searched = {(match["settings"], int(match["repeat"])) for row in rows if (match := SEARCH_ROW.fullmatch(row))}

        return {
            point
            for point in points
            if all((HEAP_PART.sub("", point), repeat) in searched for repeat in range(1, repeats + 1))
        }


@dataclass(frozen=True)
class Dispatch:
    kind: ClassVar[str] = "dispatch"

    def arguments(self) -> list[str]:
        return ["experiments", "dispatch"]


@dataclass(frozen=True)
class Experiment:
    name: str
    question: str
    parts: tuple[Part, ...]


@dataclass(frozen=True)
class Part:
    name: str
    question: str
    grid: Grid
    command: Measure | FindMinMemory | Dispatch = Measure()
    on_das5: str | None = None

    def replay(self) -> Part:
        names = {workload.name for workload in self.grid.workloads}
        once_per_trace = [
            replace(workload, generated=replace(workload.generated, efficient=[True])) if workload.generated else workload
            for workload in self.grid.workloads
            if EFFICIENT_TWINS.get(workload.name) not in names
        ]

        grid = replace(
            self.grid,
            workloads=once_per_trace,
            tables=[Tables.SERVICE_ONLY],
            export_interval_minutes=[REPLAY_EXPORT_MINUTES],
            collectors=None,
            max_heap_mb=[REPLAY_HEAP_MB],
            point_timeout_minutes=REPLAY_TIMEOUT_MINUTES,
            repeats=None,
        )

        return Part(
            name=f"{self.name}{REPLAY_SUFFIX}",
            question=f"What did the scenarios of {self.name} simulate?",
            grid=grid,
            command=Measure(keep_output=True),
        )


EFFICIENT_TWINS = {
    "marconi": "marconi_efficient",
    "solvinity": "solvinity_efficient",
    "solvinity_small": "solvinity_small_efficient",
}

REAL_TRACES = [
    Workload.stored("bitbrains-full", "traces/bitbrains-full", hosts=[64, 256, 1024]),
    Workload.stored("borg_day", "traces/borg_day", hosts=[200, 800]),
    Workload.stored("surf", "traces/surf", hosts=[277, 1000]),
    Workload.stored("borg_week", "traces/borg_week", hosts=[500, 1534]),
    Workload.stored("marconi", "traces/marconi", hosts=[972]),
    Workload.stored("marconi_efficient", "traces/marconi_efficient", hosts=[972], efficient=True),
    Workload.stored("solvinity", "traces/solvinity", hosts=[430, 108]),
    Workload.stored("solvinity_efficient", "traces/solvinity_efficient", hosts=[430, 108], efficient=True),
    Workload.stored("bitbrains-small", "traces/bitbrains-small", hosts=[16, 64]),
    Workload.stored("simple_workload", "traces/simple_workload", hosts=[1]),
]

NO_FAILURES = FailureModel.none()
EXPONENTIAL_PREFABS = [FailureModel.prefab(f"{dataset}Exp") for dataset in BETWEEN_FAILURES]
ALL_PREFABS = [FailureModel.prefab(f"{dataset}{fit}") for dataset, fits in BETWEEN_FAILURES.items() for fit in fits]

HEAP_SWEEP = Part(
    name="heap-sweep",
    question="Does a larger heap make a run faster, and what do failure models and output tables cost in time?",
    grid=Grid(
        workloads=REAL_TRACES,
        failure_models=[NO_FAILURES, *EXPONENTIAL_PREFABS],
        tables=[Tables.ALL, Tables.NONE],
        max_heap_mb=[48000, 32768, 16384, 8192, 4096, 2048, 1024],
        point_timeout_minutes=30,
    ),
    on_das5="2,520 runs in 27 h",
)

MIN_MEMORY = Part(
    name="min-memory",
    question="What is the smallest heap under which each real trace finishes, and do failure models change it?",
    grid=Grid(
        workloads=REAL_TRACES,
        failure_models=[NO_FAILURES, *ALL_PREFABS],
        tables=[Tables.NONE],
        max_heap_mb=[48000],
        point_timeout_minutes=10,
    ),
    command=FindMinMemory(increase_after=True),
    on_das5="11,425 runs in 111 h, heaps up to 8.1 GiB; 6 of the 666 searches did not fit a job of 40 minutes",
)

ROOMY_HEAP_MB = 16384
SEARCH = FindMinMemory(tolerance_mb=8)

SHAPE = Part(
    name="syn-shape",
    question="What does a task cost in heap, against a fragment, under each loader and with GPU columns?",
    grid=Grid(
        workloads=[
            Workload.synthetic(
                "shape",
                hosts=[63],
                tasks=[100, 10_000, 1_000_000],
                fragments=[1_000_000, 10_000_000, 60_000_000],
                gpu=[False, True],
                efficient=[False, True],
            ),
            Workload.synthetic(
                "single",
                hosts=[63],
                tasks=[30_000, 300_000, 3_000_000],
                fragments_per_task=[1],
                gpu=[False, True],
                efficient=[False, True],
            ),
        ],
        tables=[Tables.NONE],
        max_heap_mb=[ROOMY_HEAP_MB],
        point_timeout_minutes=10,
    ),
    command=SEARCH,
    on_das5="428 runs in 2.0 h, heaps up to 7.6 GiB",
)

LOADER = Part(
    name="syn-loader",
    question="Does the need jump where a buffer of the standard loader grows, and only for that loader?",
    grid=Grid(
        workloads=[
            Workload.synthetic(
                "small", hosts=[63], tasks=[1_000_000], fragments_per_task=[1, 4, 8, 9, 12, 13], efficient=[False, True]
            ),
            Workload.synthetic(
                "large", hosts=[63], tasks=[10_000], fragments_per_task=[1021, 1022, 1531, 1532], efficient=[False, True]
            ),
        ],
        tables=[Tables.NONE],
        max_heap_mb=[ROOMY_HEAP_MB],
        point_timeout_minutes=10,
    ),
    command=SEARCH,
    on_das5="188 runs in 0.5 h, heaps up to 3.5 GiB",
)

LIVE = Part(
    name="syn-live",
    question="What does a task cost while it is alive, and while it runs? What does a host cost?",
    grid=Grid(
        workloads=[
            Workload.synthetic(
                "live",
                hosts=[7, 625, 6250],
                tasks=[1_000_000],
                fragments_per_task=[1],
                tasks_at_once=[100, 10_000, 1_000_000],
                efficient=[False, True],
            ),
            Workload.synthetic(
                "hosts", hosts=[7, 625, 6250, 25000], tasks=[100], fragments=[1_000_000], efficient=[False, True]
            ),
        ],
        tables=[Tables.NONE],
        max_heap_mb=[ROOMY_HEAP_MB],
        point_timeout_minutes=10,
    ),
    command=SEARCH,
    on_das5="234 runs in 0.5 h, heaps up to 2.8 GiB",
)

EXPORT_MEMORY = Part(
    name="syn-export-memory",
    question="How much heap do the output tables add to a run?",
    grid=Grid(
        workloads=[
            Workload.synthetic("few-rows", hosts=[63], tasks=[1000], fragments=[10_000_000]),
            Workload.synthetic(
                "host-rows", hosts=[4000], tasks=[100], fragments=[10_000_000], task_minutes=[60_000], tasks_at_once=[100]
            ),
            Workload.synthetic(
                "task-rows", hosts=[625], tasks=[10_000], fragments=[10_000_000], task_minutes=[6000], tasks_at_once=[10_000]
            ),
            Workload.synthetic("state-rows", hosts=[63], tasks=[1_000_000], fragments=[10_000_000], task_minutes=[6]),
        ],
        tables=[Tables.NONE, Tables.ALL],
        max_heap_mb=[ROOMY_HEAP_MB],
        point_timeout_minutes=10,
    ),
    command=SEARCH,
    on_das5="68 runs in 0.3 h, heaps up to 3.3 GiB",
)

TEST_MIN_MEMORY = Part(
    name="syn-test-min-memory",
    question="The test of the heap model: what is the need of each real trace, which the model has never seen?",
    grid=Grid(workloads=REAL_TRACES, tables=[Tables.NONE], max_heap_mb=[48000], point_timeout_minutes=10),
    command=SEARCH,
    on_das5="166 runs in 1.5 h, heaps up to 7.5 GiB",
)

JOBS_AT_ONCE = 16

WEB_DISPATCH_LARGE = Part(
    name="web-dispatch-large",
    question=f"How does an OpenDC server run 2,400 simulations of two real traces on DAS-5 when {JOBS_AT_ONCE} jobs may run at once?",
    grid=Grid(
        workloads=[
            Workload.stored("surf", "traces/surf", hosts=[277, 1000]),
            Workload.stored("borg_week", "traces/borg_week", hosts=[500, 1534]),
        ],
        failure_models=[NO_FAILURES, *EXPONENTIAL_PREFABS],
        seeds=list(range(30)),
        tables=[Tables.NONE, Tables.SERVICE_ONLY],
        max_heap_mb=[ROOMY_HEAP_MB],
    ),
    command=Dispatch(),
    on_das5="2,400 runs in 227 SLURM jobs and 47 minutes, through app.opendc.cc; every run finished at its first attempt",
)

TEST_FAILURES = Part(
    name="syn-test-failures",
    question="How long does a run of each real trace take alone on a node, under each failure model, at three seeds?",
    grid=Grid(
        workloads=REAL_TRACES,
        failure_models=[NO_FAILURES, *EXPONENTIAL_PREFABS],
        seeds=[0, 1, 2],
        tables=[Tables.NONE],
        max_heap_mb=[ROOMY_HEAP_MB],
        point_timeout_minutes=30,
    ),
    on_das5="540 runs in 5.6 h",
)

SHAPING = (SHAPE, LOADER, LIVE, EXPORT_MEMORY)


def with_replays(parts: Sequence[Part]) -> tuple[Part, ...]:
    return tuple(each for part in parts for each in (part, part.replay()))


MODEL_SHAPE = Experiment(
    name="model-shape",
    question="What does the heap that a simulation needs depend on, and what shape does a model of it take?",
    parts=(HEAP_SWEEP, MIN_MEMORY, *with_replays(SHAPING)),
)

MODEL_EVALUATION = Experiment(
    name="model-evaluation",
    question="Does the model, fitted on synthetic traces alone, predict the heap that the real traces need?",
    parts=with_replays([TEST_MIN_MEMORY]),
)

DISPATCHER = Experiment(
    name="dispatcher",
    question="How does the dispatcher of an OpenDC server run 2,400 simulations that it sizes with the model?",
    parts=(WEB_DISPATCH_LARGE, TEST_FAILURES),
)

ALL = (MODEL_SHAPE, MODEL_EVALUATION, DISPATCHER)


def named(name: str) -> Experiment:
    by_name = {experiment.name: experiment for experiment in ALL}

    if name not in by_name:
        raise ValueError(f"There is no experiment '{name}'. The experiments are: {', '.join(by_name)}.")

    return by_name[name]


def parts_named(name: str) -> tuple[Part, ...]:
    experiments = {experiment.name: experiment for experiment in ALL}
    parts = {part.name: part for experiment in ALL for part in experiment.parts}

    if name in experiments:
        return experiments[name].parts
    if name in parts:
        return (parts[name],)

    raise ValueError(
        f"There is no experiment and no part '{name}'. "
        f"The experiments are: {', '.join(experiments)}. Their parts are: {', '.join(parts)}."
    )
