"""Reads the profiler's output directory and derives the quantities the figures plot."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

import pandas as pd

SECONDS_PER_DAY = 86_400

# One column per axis of the grid other than the workload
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

# Settings a grid gained later, with the value every run had before: those runs did not record it
ADDED_LATER = {"seed": 0}

# Columns that hold a name, which is text whatever it spells
NAMES = ["point", "trace", "allocation_policy", "failure_model", "checkpoint_model"]

ALL_TABLES = "ALL"
NO_TABLES = "NONE"

FINISHED = "OK"
KILLED = "TIMEOUT"
OUT_OF_MEMORY = "OOM"


@dataclass(frozen=True)
class Dataset:
    measurements: pd.DataFrame
    timelines: dict[str, pd.DataFrame]
    cpu: dict[str, pd.DataFrame]
    components: dict[str, pd.DataFrame]
    histograms: dict[str, pd.DataFrame]


def load(directory: Path) -> Dataset:
    return Dataset(
        derive(read_measurements(directory)),
        point_files(directory / "timeline"),
        point_files(directory / "cpu"),
        point_files(directory / "components"),
        point_files(directory / "histogram"),
    )


def read_measurements(directory: Path) -> pd.DataFrame:
    """The row files are the authority; the merged CSV serves when they are absent, as in a copied result set.

    A file of an older dcsim-bench lacks columns of today's grid: a row file is then skipped, and a directory that
    holds nothing newer is refused.
    """
    files = [read_csv(file) for file in sorted((directory / "rows").glob("*.csv"))]
    rows = [frame for frame in files if is_current(frame)]
    if rows:
        return pd.concat(rows, ignore_index=True)

    merged = directory / "measurements.csv"
    older_rows_alone = bool(files) and not merged.exists()

    if not older_rows_alone:
        measurements = read_csv(merged)
        if is_current(measurements):
            return measurements

    raise ValueError(
        f"The measurements in {directory} were written by an older dcsim-bench, whose grid had other columns. "
        "Measure the grid again into a new directory."
    )


def read_csv(file: Path) -> pd.DataFrame:
    """Only an empty cell is a missing value: pandas would otherwise read a model named None or NA as missing."""
    types = {name: str for name in NAMES} | {"reference": bool}
    frame = pd.read_csv(file, dtype=types, keep_default_na=False, na_values=[""])

    missing = {setting: value for setting, value in ADDED_LATER.items() if setting not in frame.columns}
    return frame.assign(**missing)


def is_current(frame: pd.DataFrame) -> bool:
    return {"reference", *SETTINGS} <= set(frame.columns)


def point_files(directory: Path) -> dict[str, pd.DataFrame]:
    """One frame per point, keyed by the file stem the profiler wrote, `<point>-<repeat>`."""
    if not directory.is_dir():
        return {}

    return {file.stem: pd.read_csv(file) for file in sorted(directory.glob("*.csv"))}


def derive(frame: pd.DataFrame) -> pd.DataFrame:
    """Adds the ratios and rates every figure reads; a killed run keeps no time ratio.

    A run is `uncapped` when it had the largest heap its trace ran under: only then is its peak heap a measurement.
    """
    frame = frame.copy()
    finished = frame["exit_reason"] == FINISHED
    exported_rows = frame["hosts"] * frame["span_s"] / frame["export_interval_s"]

    frame["uncapped"] = frame["heap_mb"] == frame.groupby("trace")["heap_mb"].transform("max")
    frame["cores"] = frame["cpu_total_s"] / frame["wall_s"]
    frame["time_ratio"] = (frame["wall_s"] / frame["predicted_seconds"]).where(finished)
    frame["heap_ratio"] = (frame["heap_after_gc_peak_mb"] / frame["predicted_heap_mb"]).where(frame["uncapped"])
    frame["export_rows"] = exported_rows.where(frame["tables"] != NO_TABLES, 0.0)
    frame["days_per_s"] = frame["span_s"] / SECONDS_PER_DAY / frame["wall_s"]
    frame["killed"] = frame["exit_reason"] == OUT_OF_MEMORY

    return frame


def collapse_repeats(frame: pd.DataFrame) -> pd.DataFrame:
    """One row per point: the median of every measured number over its repeats, the first repeat's everything else."""
    grouped = frame.groupby("point", sort=False)
    numeric = frame.select_dtypes("number").columns

    collapsed = grouped.first()
    collapsed[numeric] = grouped[numeric].median()
    collapsed["repeat"] = grouped["repeat"].min()

    return collapsed.reset_index()


def reference_points(frame: pd.DataFrame) -> pd.DataFrame:
    """The reference point of each trace: among the runs the profiler flagged, the one under the largest heap.

    The flag marks the first value of every axis but the heap. A trace without a flagged run has no row.
    """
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


def axis(frame: pd.DataFrame, column: str) -> pd.DataFrame:
    """The reference point of each trace and the points that differ from it in `column` alone, one row per point."""
    reference = reference_points(frame).set_index("trace")
    matches = pd.Series(True, index=frame.index)

    for setting in SETTINGS:
        if setting != column:
            matches &= frame[setting] == frame["trace"].map(reference[setting])

    return collapse_repeats(frame[matches])


def with_and_without_export(frame: pd.DataFrame) -> pd.DataFrame:
    """Per trace, the finished points on the tables axis that export every table and none, flagged by `exporting`."""
    points = axis(frame, "tables")
    compared = points["tables"].isin([ALL_TABLES, NO_TABLES])
    points = points[(points["exit_reason"] == FINISHED) & compared]

    return points.assign(exporting=points["tables"] != NO_TABLES)
