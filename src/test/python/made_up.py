from __future__ import annotations

import math
import tempfile
from pathlib import Path
from typing import NamedTuple

import numpy as np
import pandas as pd
from factory import alone_frame, row, write_csv, write_dispatch

from dcsim_lab.bench import Bench
from dcsim_lab.experiments import (
    HEAP_SWEEP,
    MIN_MEMORY,
    REAL_TRACES,
    SHAPING,
    TEST_FAILURES,
    TEST_MIN_MEMORY,
    WEB_DISPATCH_LARGE,
    Part,
)
from dcsim_lab.heap_model import TwoPhaseHeap, slots, terms
from dcsim_lab.replays import COUNTED, files_of
from dcsim_lab.results import Store
from dcsim_lab.study import EFFICIENT_LOADER, TRACE_FEATURES_FILE, HeapStudy, generated

WEIGHTS = np.array([15.0, 1.0, 270.0, 150.0, 620.0, 1450.0, 3.5])
CORES_OF_A_HOST = 16

CURRENT_MODEL_OVER_NEED = 3
NEED_UNDER_FAILURES_OVER_NEED = 1.1
NO_FAILURES = "nofail"
FAILURE_MODELS = ("Lanl05Exp", "G5k06Exp", "Overnet03Exp")
SWEPT_HEAPS = (48000, 8192)
HELD_OVER_NEED = 2.0

class RealTrace(NamedTuple):
    tasks: int
    fragments_per_task: int
    gpu_columns: bool


REAL = {
    "bitbrains-full": RealTrace(1_000, 9_000, False),
    "borg_day": RealTrace(200_000, 1, False),
    "surf": RealTrace(190_000, 200, False),
    "borg_week": RealTrace(2_900_000, 1, False),
    "marconi": RealTrace(70_000, 1_200, True),
    "marconi_efficient": RealTrace(70_000, 1_200, True),
    "solvinity": RealTrace(1_900, 40_000, False),
    "solvinity_efficient": RealTrace(1_900, 40_000, False),
    "bitbrains-small": RealTrace(50, 5_000, False),
    "simple_workload": RealTrace(1, 1, False),
}
ALIVE_AT_ONCE = 1_000


def study(root: Path, bench: Bench) -> HeapStudy:
    store = Store(root)

    for part in SHAPING:
        pairs = synthetic_pairs(part, bench, store)
        searched(store, part, pairs)
        replayed(store, part, pairs)

    pairs = real_pairs(store)
    for part in (TEST_MIN_MEMORY, MIN_MEMORY, HEAP_SWEEP):
        listed(store, part)

    searched(store, TEST_MIN_MEMORY, pairs)
    replayed(store, TEST_MIN_MEMORY, pairs)
    searched(store, MIN_MEMORY, pairs, failure_models=(NO_FAILURES, *FAILURE_MODELS))
    measured(store, HEAP_SWEEP, pairs, heaps=SWEPT_HEAPS)

    write_dispatch(store.directory(WEB_DISPATCH_LARGE.name))
    store.directory(TEST_FAILURES.name).mkdir(parents=True)
    write_csv(alone_frame(), store.directory(TEST_FAILURES.name) / "measurements.csv")

    return HeapStudy(store, traces=root)


def synthetic_pairs(part: Part, bench: Bench, store: Store) -> pd.DataFrame:
    with tempfile.TemporaryDirectory() as directory:
        workloads = bench.workloads(part.grid.write(Path(directory) / "grid.json"), Path(directory))

    out = store.directory(part.name)
    out.mkdir(parents=True, exist_ok=True)
    (out / "workloads.csv").write_text(workloads)

    described = generated(pd.read_csv(out / "workloads.csv"))
    hosts = {workload.name: workload.hosts for workload in part.grid.workloads}
    entry = described["trace"].str.replace(r"-t\d.*$", "", regex=True)

    pairs = described.assign(hosts=entry.map(hosts)).explode("hosts").astype({"hosts": int}).reset_index(drop=True)
    return with_need(pairs.assign(alive_at_once=pairs["tasks_at_once"], first_hosts=False))


def real_pairs(store: Store) -> pd.DataFrame:
    rows, known = [], []

    for workload in REAL_TRACES:
        tasks, per_task, gpu = REAL[workload.name]
        trace = {
            "tasks": tasks,
            "fragments": tasks * per_task,
            "gpu": gpu,
            "gpu_columns": gpu,
            "fragments_per_task": float(per_task),
            "slots": float(slots(np.array([per_task]))[0] * tasks),
        }
        known.append({"path": workload.path, **trace, "per_task": str(per_task), "per_task_counts": str(tasks)})

        for hosts in workload.hosts:
            counts = {"per_task": np.array([per_task]), "per_task_counts": np.array([tasks])}
            pair = {"trace": workload.name, "efficient": bool(workload.efficient), "hosts": hosts}
            rows.append({**pair, "first_hosts": hosts == workload.hosts[0], **trace, **counts})

    store.root.mkdir(parents=True, exist_ok=True)
    pd.DataFrame(known).to_csv(store.root / TRACE_FEATURES_FILE, index=False)

    return with_need(pd.DataFrame(rows).assign(alive_at_once=ALIVE_AT_ONCE))


def with_need(pairs: pd.DataFrame) -> pd.DataFrame:
    alive = np.minimum(pairs["alive_at_once"], pairs["tasks"])
    counted = pairs.assign(peak_alive=alive, peak_active=np.minimum(alive, pairs["hosts"] * CORES_OF_A_HOST))

    return counted.assign(need_mb=np.ceil(TwoPhaseHeap().predict(terms(counted), WEIGHTS)).astype(int))


def listed(store: Store, part: Part) -> None:
    out = store.directory(part.name)
    out.mkdir(parents=True, exist_ok=True)

    lines = ["trace,generated,loader,tasks,fragments"]
    for workload in REAL_TRACES:
        tasks, per_task, gpu = REAL[workload.name]
        loader = EFFICIENT_LOADER if workload.efficient else "trace"
        lines.append(f"{workload.name},false,{loader},{tasks},{tasks * per_task}")

    (out / "workloads.csv").write_text("\n".join(lines) + "\n")


def searched(store: Store, part: Part, pairs: pd.DataFrame, failure_models: tuple[str, ...] = (NO_FAILURES,)) -> None:
    runs = []

    for pair in pairs.itertuples():
        for failure_model in failure_models:
            need = math.ceil(pair.need_mb * (NEED_UNDER_FAILURES_OVER_NEED if failure_model == FAILURE_MODELS[-1] else 1.0))
            start = CURRENT_MODEL_OVER_NEED * need

            for heap, ending in bisection(start, need).items():
                finished = ending == "OK"
                runs.append(
                    run_of(pair, heap, failure_model)
                    | {"predicted_heap_mb": float(start), "exit_reason": ending, "exit_code": 0 if finished else 3}
                )

    write(store, part, runs)


def bisection(start: int, need: int) -> dict[int, str]:
    low, high, heap = 0, 2 * start, start
    runs = {}

    while heap not in runs:
        runs[heap] = "OK" if heap >= need else "OOM"
        low, high = (low, heap) if heap >= need else (heap, high)
        heap = (high + low) // 2

    return runs


def measured(store: Store, part: Part, pairs: pd.DataFrame, heaps: tuple[int, ...]) -> None:
    runs = [
        run_of(pair, heap, NO_FAILURES)
        | {"rss_peak_mb": HELD_OVER_NEED * pair.need_mb * heap / min(heaps), "wall_s": 2.0 + pair.fragments / 1e6}
        for pair in pairs.itertuples()
        for heap in heaps
    ]
    write(store, part, runs)


def run_of(pair, heap: int, failure_model: str) -> dict:
    return row(
        pair.trace,
        hosts=pair.hosts,
        heap_mb=heap,
        tables="NONE",
        failure_model=failure_model,
        tasks=pair.tasks,
        fragments=pair.fragments,
        loader=EFFICIENT_LOADER if pair.efficient else "trace",
        reference=pair.first_hosts and failure_model == NO_FAILURES,
    )


def write(store: Store, part: Part, runs: list[dict]) -> None:
    out = store.directory(part.name)
    out.mkdir(parents=True, exist_ok=True)
    write_csv(pd.DataFrame(runs), out / "measurements.csv")


def replayed(store: Store, part: Part, pairs: pd.DataFrame) -> None:
    counts = pairs.assign(
        files=[files_of(trace) for trace in pairs["trace"]],
        loader=EFFICIENT_LOADER,
        failure=NO_FAILURES,
        checkpoints="nockpt",
        seed=0,
        exit=0,
        simulated_h=24.0,
        tasks_total=pairs["tasks"],
        tasks_completed=pairs["tasks"],
        tasks_terminated=0,
        attempts_failure=0,
        peak_pending=pairs["peak_alive"] - pairs["peak_active"],
        running_task_hours=pairs["tasks"] * 1.0,
    )

    out = store.directory(part.replay().name)
    out.mkdir(parents=True, exist_ok=True)

    scenario = ["files", "loader", "hosts", "failure", "checkpoints", "seed", "exit"]
    counts.drop_duplicates(["files", "hosts"])[[*scenario, *COUNTED]].to_csv(out / "replays.csv", index=False)
