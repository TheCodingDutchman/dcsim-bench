from __future__ import annotations

from functools import cached_property
from pathlib import Path
from typing import NamedTuple

import numpy as np
import pandas as pd

from .experiments import EFFICIENT_TWINS, SHAPING, TEST_MIN_MEMORY, Part, with_replays
from .heap_model import CHOSEN, VARIANTS, TwoPhaseHeap, left_out, slots, spread, task_costs, terms
from .replays import replays, with_replay
from .results import NO_TABLES, SEARCH, WORKLOADS_FILE, Store, need_of_each_search, searches

SHAPED_FROM = tuple(part.name for part in with_replays(SHAPING))
TESTED_ON = tuple(part.name for part in with_replays([TEST_MIN_MEMORY]))

TRACE_FEATURES_FILE = "trace-features.csv"
SPELLED = ["per_task", "per_task_counts"]
PROPERTIES = ["tasks", "fragments", "task_minutes", "tasks_at_once", "cores", "steady", "staggered", "gpu"]
EFFICIENT_LOADER = "efficient-trace"

CURRENT = "current model"
FITTED = "fitted model"

SEEN = "seen"
UNSEEN = "unseen"


class HeapStudy:
    def __init__(self, store: Store, traces: Path) -> None:
        self.store = store
        self.traces = traces
        self.model: TwoPhaseHeap = VARIANTS[CHOSEN]

    @cached_property
    def needs(self) -> pd.DataFrame:
        return pd.concat([self.searched(part) for part in SHAPING], ignore_index=True)

    @cached_property
    def rows(self) -> pd.DataFrame:
        return fitted_rows(self.needs)

    @cached_property
    def shaped(self) -> Shaped:
        return shape(self.rows)

    @cached_property
    def weights(self) -> np.ndarray:
        fitted = self.shaped.weights
        return fitted[fitted["model"] == CHOSEN]["value"].to_numpy()

    @cached_property
    def real_pairs(self) -> pd.DataFrame:
        return self.searched(TEST_MIN_MEMORY)

    @cached_property
    def test(self) -> pd.DataFrame:
        pairs = self.real_pairs

        table = pairs[["trace", "family", "hosts", "fragments", "need_mb"]].copy()
        table[CURRENT] = pairs["predicted_heap_mb"]
        table[FITTED] = self.model.predict(pairs, self.weights)

        return table

    def searched(self, part: Part) -> pd.DataFrame:
        runs = self.store.measurements(part.name)
        predicted = runs.groupby(SEARCH)["predicted_heap_mb"].first()

        table = searches(runs).join(need_of_each_search(runs), on=SEARCH).join(predicted, on=SEARCH)
        table = table.assign(part=part.name, censored=table["need_mb"].isna())
        table = table.join(self.described(part), on="trace")

        replay = part.replay().name
        try:
            return terms(with_replay(table, replays(self.store.directory(replay))))
        except ValueError as missing:
            raise ValueError(f"{part.name}: {missing} Run {replay} first.") from None

    def described(self, part: Part) -> pd.DataFrame:
        file = self.store.directory(part.name) / WORKLOADS_FILE
        if not file.is_file():
            raise ValueError(f"{file} is missing. `dcsim-lab run {part.name}` writes it, and measures nothing twice.")

        workloads = pd.read_csv(file)
        made, kept = workloads[workloads["generated"]], workloads[~workloads["generated"]]

        traces = [generated(made)] if len(made) else []
        if len(kept):
            traces.append(self.stored(part, kept))

        return pd.concat(traces, ignore_index=True).set_index("trace")

    def stored(self, part: Part, workloads: pd.DataFrame) -> pd.DataFrame:
        paths = {workload.name: workload.path for workload in part.grid.workloads}
        standard_of = {twin: name for name, twin in EFFICIENT_TWINS.items()}
        known = self.trace_features(sorted(paths[trace] for trace in workloads["trace"]))

        rows = [
            {
                "trace": workload.trace,
                "family": standard_of.get(workload.trace, workload.trace),
                "efficient": workload.loader == EFFICIENT_LOADER,
                **known[paths[workload.trace]],
            }
            for workload in workloads.itertuples()
        ]

        return pd.DataFrame(rows)

    def trace_features(self, paths: list[str]) -> dict[str, dict]:
        file = self.store.root / TRACE_FEATURES_FILE
        table = pd.read_csv(file) if file.is_file() else pd.DataFrame(columns=["path"])
        unread = [path for path in paths if path not in set(table["path"])]

        absent = [path for path in unread if not (self.traces / path).is_dir()]
        if absent:
            raise ValueError(
                f"{file} does not describe {', '.join(absent)}, and {self.traces.resolve()} does not hold them. "
                f"Name the directory that holds these traces with --traces, or copy {TRACE_FEATURES_FILE} "
                "from the results root of the measurements."
            )

        if unread:
            added = pd.DataFrame([{"path": path} | read_from_parquet(self.traces / path) for path in unread])
            added[SPELLED] = added[SPELLED].map(spelled)

            table = pd.concat([table, added], ignore_index=True)
            file.parent.mkdir(parents=True, exist_ok=True)
            table.to_csv(file, index=False)

        table[SPELLED] = table[SPELLED].map(numbers)
        return table.set_index("path").to_dict("index")

    def write_tables(self, out: Path) -> None:
        out.mkdir(parents=True, exist_ok=True)
        listed = [column for column in self.needs.columns if not column.startswith(("kept_", "buffer_", "per_task"))]

        self.shaped.weights.to_csv(out / "weights.csv", index=False)
        self.shaped.summary.to_csv(out / "variants.csv", index=False)
        task_costs(self.weights).to_csv(out / "task-costs.csv", index=False)
        self.needs[listed].to_csv(out / "needs.csv", index=False)


class Shaped(NamedTuple):
    summary: pd.DataFrame
    weights: pd.DataFrame
    predictions: pd.DataFrame


def shape(rows: pd.DataFrame) -> Shaped:
    summaries, weights = [], []
    predictions = rows[["part", "trace", "family", "hosts", "need_mb", "failed_mb"]].copy()

    for name, model in VARIANTS.items():
        fitted = model.fit(rows)
        seen = model.predict(rows, fitted)
        unseen = left_out(rows, model.fit, model.predict)

        judged = {"model": name}
        judged |= {f"{SEEN}: {key}": value for key, value in spread(seen / rows["need_mb"]).items()}
        judged |= {f"{UNSEEN}: {key}": value for key, value in spread(unseen / rows["need_mb"]).items()}

        summaries.append(judged)
        weights += [{"model": name, "term": term, "value": float(value)} for term, value in zip(model.names(), fitted)]
        predictions[name] = seen
        predictions[f"{name}, {UNSEEN}"] = unseen

    return Shaped(pd.DataFrame(summaries), pd.DataFrame(weights), predictions)


def fitted_rows(needs: pd.DataFrame) -> pd.DataFrame:
    rows = needs[(needs["tables"] == NO_TABLES) & ~needs["censored"]]
    return rows.drop_duplicates(["family", "efficient", "hosts"], keep="first").reset_index(drop=True)


def generated(workloads: pd.DataFrame) -> pd.DataFrame:
    rows = []

    for trace in workloads.itertuples():
        evenly, tasks_with_one_more = divmod(trace.fragments, trace.tasks)
        uneven = tasks_with_one_more > 0
        per_task = np.array([evenly, evenly + 1]) if uneven else np.array([evenly])
        counts = np.array([trace.tasks - tasks_with_one_more, tasks_with_one_more]) if uneven else np.array([trace.tasks])

        rows.append(
            {
                "trace": trace.trace,
                "family": "-".join(f"{name}={getattr(trace, name)}" for name in PROPERTIES),
                "efficient": trace.loader == EFFICIENT_LOADER,
                "tasks": trace.tasks,
                "fragments": trace.fragments,
                "gpu": bool(trace.gpu),
                "gpu_columns": bool(trace.gpu),
                "tasks_at_once": trace.tasks_at_once,
                "fragments_per_task": trace.fragments / trace.tasks,
                "slots": float((slots(per_task) * counts).sum()),
                "per_task": per_task,
                "per_task_counts": counts,
            }
        )

    return pd.DataFrame(rows)


def read_from_parquet(directory: Path) -> dict:
    import pyarrow.parquet as pq

    fragments = pq.ParquetFile(directory / "fragments.parquet")
    gpu_columns = "gpu_usage" in fragments.schema_arrow.names
    table = fragments.read(columns=["id", "gpu_usage"] if gpu_columns else ["id"])

    task = table.column("id").to_numpy()
    first = np.r_[True, task[1:] != task[:-1]]
    if first.sum() != len(np.unique(task)):
        task = np.sort(task, kind="stable")
        first = np.r_[True, task[1:] != task[:-1]]

    per_task, counts = np.unique(np.bincount(np.cumsum(first) - 1), return_counts=True)

    return {
        "tasks": pq.ParquetFile(directory / "tasks.parquet").metadata.num_rows,
        "fragments": len(task),
        "gpu": gpu_columns and bool((table.column("gpu_usage").to_numpy() > 0).any()),
        "gpu_columns": gpu_columns,
        "fragments_per_task": len(task) / int(first.sum()),
        "slots": float((slots(per_task) * counts).sum()),
        "per_task": per_task,
        "per_task_counts": counts,
    }


def spelled(numbers: np.ndarray) -> str:
    return " ".join(str(number) for number in numbers)


def numbers(text) -> np.ndarray:
    return np.array([int(number) for number in str(text).split()], dtype=np.int64)
