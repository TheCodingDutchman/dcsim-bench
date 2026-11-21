"""The searches of `dcsim-bench experiments find-min-memory`, found again in the runs they left behind.

A search logs the minimum heap it settles on but writes only its runs. The minimum is recovered by replaying the
bisection of `runReqMemProbePoint` in IdealMemory.kt with the outcome that each run recorded. Keep the two in step.
"""

from __future__ import annotations

import pandas as pd

from .data import KILLED, OUT_OF_MEMORY, SETTINGS

# The search stops once its bounds are closer than this many MiB
RESOLUTION_MB = 64

# What makes two runs part of the same search: every setting but the heap, and the repeat
KEY = ["trace", *[setting for setting in SETTINGS if setting != "heap_mb"], "repeat"]

COLUMNS = [*KEY, "start_mb", "failed_mb", "finished_mb", "minimum_mb", "settled"]


def searches(frame: pd.DataFrame) -> pd.DataFrame:
    """One row per search: where it started, the bounds it closed in on, and the minimum it logged.

    `settled` is false for a search that gave up because its runs timed out at the predicted heap and at twice it.
    Runs that do not answer every step of a search, such as the heap axis of a grid, leave no row.
    """
    rows = []

    for key, runs in frame.groupby(KEY, sort=False):
        found = replay(runs)
        if found is not None:
            rows.append(dict(zip(KEY, key)) | found)

    # Typed even when empty: an untyped `settled` would select columns, not rows, when used as a mask
    return pd.DataFrame(rows, columns=COLUMNS).astype({"settled": bool})


def replay(runs: pd.DataFrame) -> dict | None:
    """The bisection of one search, step by step; None as soon as a step asks for a heap no run had."""
    outcomes = dict(zip(runs["heap_mb"], runs["exit_reason"]))

    # The search starts at the shipped prediction, which Kotlin's toInt() truncates
    start = int(runs["predicted_heap_mb"].iloc[0])
    low, high, heap = 0, 2 * start, start
    step = 0

    while True:
        if heap not in outcomes:
            return None

        ending = outcomes[heap]
        timed_out = ending == KILLED

        if timed_out and step == 0:
            low, heap = heap, high
        elif timed_out and step == 1 and heap == high:
            return found(start, low, high, heap, settled=False)
        else:
            if ending in (OUT_OF_MEMORY, KILLED):
                low = heap
            else:
                high = heap
            heap = (high + low) // 2

        step += 1
        if high - low < RESOLUTION_MB:
            return found(start, low, high, heap, settled=True)


def found(start: int, low: int, high: int, minimum: int, settled: bool) -> dict:
    return {
        "start_mb": start,
        "failed_mb": low,
        "finished_mb": high,
        "minimum_mb": minimum,
        "settled": settled,
    }


def runs_of_searches(frame: pd.DataFrame) -> pd.DataFrame:
    """Every run that belongs to a search, with its search's numbers and its heap as a multiple of the minimum."""
    found = searches(frame)
    runs = frame.merge(found, on=KEY, how="inner")

    return runs.assign(heap_vs_minimum=runs["heap_mb"] / runs["minimum_mb"])
