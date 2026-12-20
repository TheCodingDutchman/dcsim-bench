from __future__ import annotations

import io
from dataclasses import dataclass
from functools import cache
from pathlib import Path

import pandas as pd

SETTINGS = [
    "hosts",
    "allocation_policy",
    "failure_model",
    "checkpoint_model",
    "export_interval_s",
    "tables",
    "sample_fraction",
    "seed",
    "collector",
    "heap_mb",
]

ADDED_LATER = {"seed": 0}

ALWAYS_TEXT = ["point", "trace", "allocation_policy", "failure_model", "checkpoint_model"]

MISSING_VALUES = {"keep_default_na": False, "na_values": [""]}

NO_TABLES = "NONE"

FINISHED = "OK"
KILLED = "TIMEOUT"
OUT_OF_MEMORY = "OOM"

GRID_FILE = "grid.json"
WORKLOADS_FILE = "workloads.csv"
REPLAYS_FILE = "replays.csv"
MEASUREMENTS_FILE = "measurements.csv"

DISPATCHED_EXPERIMENTS_FILE = "experiments.csv"
ATTEMPTS_FILE = "attempts.csv"
EXECUTIONS_FILE = "executions.csv"
CAPACITY_FILE = "capacity.csv"

SEARCH_RESOLUTION_MB = 64
SEARCH = ["trace", *[setting for setting in SETTINGS if setting != "heap_mb"], "repeat"]
SEARCH_COLUMNS = [*SEARCH, "start_mb", "failed_mb", "finished_mb", "minimum_mb", "settled"]


@dataclass(frozen=True)
class Store:
    root: Path

    def directory(self, part: str) -> Path:
        return self.root / f"out-{part}"

    def figures(self, experiment: str) -> Path:
        return self.root / "figures" / experiment

    def tables(self, experiment: str) -> Path:
        return self.root / "tables" / experiment

    def has(self, part: str) -> bool:
        return self.runs(part) > 0

    def runs(self, part: str) -> int:
        directory = self.directory(part)
        if self.was_dispatched(part):
            return len(pd.read_csv(directory / ATTEMPTS_FILE).drop_duplicates(["experiment", "point"]))

        rows = len(row_names(directory))
        if rows:
            return rows

        return max(lines_below_the_header(directory / MEASUREMENTS_FILE), lines_below_the_header(directory / REPLAYS_FILE))

    def measurements(self, part: str) -> pd.DataFrame:
        return read_once(self.directory(part))

    def was_dispatched(self, part: str) -> bool:
        return (self.directory(part) / ATTEMPTS_FILE).is_file()

    def dispatched(self, part: str) -> Dispatched:
        return Dispatched.read(self.directory(part))


@dataclass(frozen=True)
class Dispatched:
    experiments: pd.DataFrame
    attempts: pd.DataFrame
    executions: pd.DataFrame
    capacity: pd.DataFrame

    @classmethod
    def read(cls, directory: Path) -> Dispatched:
        return cls(
            experiments=cls.table(directory / DISPATCHED_EXPERIMENTS_FILE, ["submitted_at"]),
            attempts=cls.table(directory / ATTEMPTS_FILE, []),
            executions=cls.table(directory / EXECUTIONS_FILE, ["created_at", "started_at", "settled_at"]),
            capacity=cls.table(directory / CAPACITY_FILE, ["time"]),
        )

    @staticmethod
    def table(file: Path, moments: list[str]) -> pd.DataFrame:
        if not file.is_file():
            return pd.DataFrame(columns=moments)

        frame = pd.read_csv(file, **MISSING_VALUES)
        in_utc = {moment: pd.to_datetime(frame[moment], format="ISO8601", utc=True) for moment in moments}

        return frame.assign(**in_utc)


@cache
def read_once(directory: Path) -> pd.DataFrame:
    return read_measurements(directory)


def read_measurements(directory: Path) -> pd.DataFrame:
    files = read_rows(directory / "rows")
    rows = [frame for frame in files if is_current(frame)]
    if rows:
        return pd.concat(rows, ignore_index=True)

    merged = directory / MEASUREMENTS_FILE
    older_rows_alone = bool(files) and not merged.exists()

    if not older_rows_alone:
        measurements = read_csv(merged)
        if is_current(measurements):
            return measurements

    raise ValueError(
        f"The measurements in {directory} were written by an older dcsim-bench, whose grid had other columns. "
        "Measure the grid again into a new directory."
    )


def read_rows(directory: Path) -> list[pd.DataFrame]:
    by_header: dict[str, list[str]] = {}

    for file in sorted(directory.glob("*.csv")):
        header, _, rows = file.read_text().partition("\n")
        by_header.setdefault(header, []).append(rows.rstrip("\n"))

    return [read_csv(io.StringIO("\n".join([header, *rows]))) for header, rows in by_header.items()]


def read_csv(source: Path | io.StringIO) -> pd.DataFrame:
    types = {name: str for name in ALWAYS_TEXT} | {"reference": bool}
    frame = pd.read_csv(source, dtype=types, **MISSING_VALUES)
    added_since = {setting: value for setting, value in ADDED_LATER.items() if setting not in frame.columns}

    return frame.assign(**added_since)


def is_current(frame: pd.DataFrame) -> bool:
    return {"reference", *SETTINGS} <= set(frame.columns)


def row_names(directory: Path) -> set[str]:
    return {file.stem for file in (directory / "rows").glob("*.csv")}


def lines_below_the_header(file: Path) -> int:
    if not file.is_file():
        return 0

    with file.open() as lines:
        return max(sum(1 for line in lines) - 1, 0)


def refuse_older_rows(directory: Path) -> None:
    headers = set()
    for file in (directory / "rows").glob("*.csv"):
        with file.open() as lines:
            headers.add(lines.readline().strip())

    merged = directory / MEASUREMENTS_FILE
    if not headers and merged.is_file():
        with merged.open() as lines:
            headers.add(lines.readline().strip())

    if any(not {"reference", *SETTINGS} <= set(header.split(",")) for header in headers):
        raise ValueError(
            f"{directory} holds results of an older dcsim-bench, whose grid had other columns. "
            "New runs would stand beside them. Measure into another results root with --results."
        )


def collapse_repeats(frame: pd.DataFrame) -> pd.DataFrame:
    grouped = frame.groupby("point", sort=False)
    numeric = frame.select_dtypes("number").columns

    collapsed = grouped.first()
    collapsed[numeric] = grouped[numeric].median()
    collapsed["repeat"] = grouped["repeat"].min()

    return collapsed.reset_index()


def reference_points(frame: pd.DataFrame) -> pd.DataFrame:
    flagged = frame[frame["reference"]]
    others = [setting for setting in SETTINGS if setting != "heap_mb"]

    values = flagged.groupby("trace")[others].nunique()
    mixed = values[(values > 1).any(axis=1)]
    if not mixed.empty:
        trace = mixed.index[0]
        settings = ", ".join(mixed.columns[mixed.iloc[0] > 1])
        raise ValueError(
            f"The reference runs of {trace} disagree on {settings}: "
            "this directory mixes the results of grids with different first values. "
            "Give each grid an output directory of its own."
        )

    largest = flagged["heap_mb"] == flagged.groupby("trace")["heap_mb"].transform("max")
    return collapse_repeats(flagged[largest])


def on_reference_hosts(frame: pd.DataFrame) -> pd.DataFrame:
    hosts = reference_points(frame).set_index("trace")["hosts"]
    return frame[frame["hosts"] == frame["trace"].map(hosts)]


def need_of_each_search(frame: pd.DataFrame) -> pd.Series:
    finished = frame[frame["exit_reason"] == FINISHED]
    return finished.groupby(SEARCH)["heap_mb"].min().rename("need_mb")


def searches(frame: pd.DataFrame) -> pd.DataFrame:
    rows = []

    for key, runs in frame.groupby(SEARCH, sort=False):
        found = bisection(runs)
        if found is not None:
            rows.append(dict(zip(SEARCH, key)) | found)

    return pd.DataFrame(rows, columns=SEARCH_COLUMNS).astype({"settled": bool})


def bisection(runs: pd.DataFrame) -> dict | None:
    # Mirrors runReqMemProbePoint in IdealMemory.kt: keep the two in step.
    outcomes = dict(zip(runs["heap_mb"], runs["exit_reason"]))

    start = int(runs["predicted_heap_mb"].iloc[0])
    low, high, heap = 0, 2 * start, start
    step = 0
    tried = set()

    def found(settled: bool) -> dict:
        return {"start_mb": start, "failed_mb": low, "finished_mb": high, "minimum_mb": heap, "settled": settled}

    while heap in outcomes and heap not in tried:
        tried.add(heap)
        ending = outcomes[heap]
        timed_out = ending == KILLED

        if timed_out and step == 0:
            low, heap = heap, high
        elif timed_out and step == 1 and heap == high:
            return found(settled=False)
        else:
            if ending in (OUT_OF_MEMORY, KILLED):
                low = heap
            else:
                high = heap
            heap = (high + low) // 2

        step += 1

    return found(settled=True) if high - low < SEARCH_RESOLUTION_MB else None


def runs_of_searches(frame: pd.DataFrame) -> pd.DataFrame:
    runs = frame.merge(searches(frame), on=SEARCH, how="inner")
    return runs.assign(heap_vs_minimum=runs["heap_mb"] / runs["minimum_mb"])
