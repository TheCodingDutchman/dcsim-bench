from __future__ import annotations

from pathlib import Path

import pandas as pd

from .experiments import EFFICIENT_TWINS
from .results import REPLAYS_FILE, read_measurements

KEPT_OUTPUT = "output"
SERVICE_TABLE = "service.parquet"
MS_PER_HOUR = 3.6e6
EFFICIENT_LOADER_SUFFIX = "-eff"

SCENARIO = ["files", "hosts", "failure", "checkpoints", "seed"]
COUNTED = [
    "simulated_h",
    "tasks_total",
    "tasks_completed",
    "tasks_terminated",
    "attempts_failure",
    "peak_pending",
    "peak_active",
    "peak_alive",
    "running_task_hours",
]


def replays(directory: Path) -> pd.DataFrame:
    file = directory / REPLAYS_FILE
    kept = sorted(path for path in (directory / KEPT_OUTPUT).glob("*") if path.is_dir())

    if file.is_file() and len(kept) <= len(pd.read_csv(file)):
        return pd.read_csv(file)
    if not kept:
        raise ValueError(f"{directory} holds no replays.")

    runs = read_measurements(directory)
    runs = runs.assign(run=runs["point"] + "-" + runs["repeat"].astype(str)).set_index("run")
    table = pd.DataFrame([scenario_of(runs.loc[path.name]) | counted(path) for path in kept if path.name in runs.index])

    table.to_csv(file, index=False)
    return table


def scenario_of(run: pd.Series) -> dict:
    return {
        "files": files_of(run["trace"]),
        "loader": run["loader"],
        "hosts": int(run["hosts"]),
        "failure": run["failure_model"],
        "checkpoints": run["checkpoint_model"],
        "seed": int(run["seed"]),
        "exit": int(run["exit_code"]),
    }


def files_of(trace: str) -> str:
    return EFFICIENT_TWINS.get(trace, trace).removesuffix(EFFICIENT_LOADER_SUFFIX)


def counted(kept: Path) -> dict:
    import pyarrow.parquet as pq

    tables = list(kept.rglob(SERVICE_TABLE))
    return simulated(pq.read_table(tables[0]).to_pandas()) if tables else {}


def simulated(service: pd.DataFrame) -> dict:
    last = service.iloc[-1]

    between_exports = service["timestamp"].diff()
    before_the_first_export = between_exports.median() if len(service) > 1 else 0.0
    steps = between_exports.fillna(before_the_first_export)
    running = (service["tasks_active"] + service["tasks_active"].shift(fill_value=service["tasks_active"].iloc[0])) / 2

    return {
        "simulated_h": float(service["timestamp"].max() - service["timestamp"].min()) / MS_PER_HOUR,
        "tasks_total": int(last["tasks_total"]),
        "tasks_completed": int(last["tasks_completed"]),
        "tasks_terminated": int(last["tasks_terminated"]),
        "attempts_failure": int(last["attempts_failure"]),
        "peak_pending": int(service["tasks_pending"].max()),
        "peak_active": int(service["tasks_active"].max()),
        "peak_alive": int((service["tasks_pending"] + service["tasks_active"]).max()),
        "running_task_hours": float((running * steps).sum()) / MS_PER_HOUR,
    }


def with_replay(searched: pd.DataFrame, replayed: pd.DataFrame) -> pd.DataFrame:
    finished = replayed[replayed["exit"] == 0]
    one_loader = finished.sort_values("loader").drop_duplicates(SCENARIO).set_index(SCENARIO)[COUNTED]

    scenarios = pd.DataFrame(
        {
            "files": [files_of(trace) for trace in searched["trace"]],
            "hosts": searched["hosts"].to_numpy(),
            "failure": searched["failure_model"].to_numpy(),
            "checkpoints": searched["checkpoint_model"].to_numpy(),
            "seed": searched["seed"].to_numpy(),
        },
        index=searched.index,
    )

    counts = scenarios.join(one_loader, on=SCENARIO)[COUNTED]
    missing = int(counts["peak_alive"].isna().sum())
    if missing:
        raise ValueError(f"{missing} of {len(searched)} measured scenarios have no finished replay.")

    return searched.join(counts)
