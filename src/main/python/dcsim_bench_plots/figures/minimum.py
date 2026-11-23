"""Where the searches found the minimum heap, one row per trace and number of hosts.

A row gathers the searches of its trace and hosts, whatever their other settings: the heaps they tried, the minimums
they logged, and the prediction they started from. A row whose minimums fall on one mark is a workload whose other
settings do not change the memory it needs. The gap between the prediction and the minimum is how far off the
prediction was.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D

from .. import style
from ..data import FINISHED, KILLED, OUT_OF_MEMORY, Dataset
from ..search import runs_of_searches, searches
from .heap import heap_axis

NAME = "minimum"

PAIR = ["trace", "hosts"]

FINISHED_COLOR = style.PALETTE[0]

# How the heaps of a row are drawn by the way a run under them ended; any other ending counts as enough memory
RUNS = {
    FINISHED: ({"marker": "o", "markersize": 3, "markeredgewidth": 0, "color": FINISHED_COLOR}, "a run finished"),
    OUT_OF_MEMORY: (
        {"marker": "x", "markersize": 3.5, "markeredgewidth": 0.8, "color": style.MUTED},
        "a run ran out of memory",
    ),
    KILLED: (
        {"marker": "^", "markersize": 4, "markerfacecolor": "none", "color": style.MUTED},
        style.KILLED_LABEL,
    ),
}
OTHER = ({"marker": "o", "markersize": 4, "markerfacecolor": "none", "color": style.MUTED}, "a run failed otherwise")

MINIMUMS = {"color": style.INK, "linewidth": 2.2, "solid_capstyle": "butt"}
MINIMUM_END = {"marker": "|", "markersize": 11, "markeredgewidth": 1.6, "color": style.INK}
PREDICTION = {
    "marker": "D",
    "markersize": 6,
    "markerfacecolor": "none",
    "markeredgecolor": style.INK,
    "markeredgewidth": 0.8,
}

# The right edges of the three columns of numbers, in points to the right of the plot
COLUMN_ENDS = (74, 132, 176)
HEADERS = ("Minimum", "Prediction\n÷ minimum", "Searches")

ROW_HEIGHT = 0.22


def search_rows(frame: pd.DataFrame) -> pd.DataFrame:
    """One row per trace and hosts, from the smallest trace down: its settled searches and the range of their minimums.

    `closest` and `farthest` are how many times the minimum fits into the prediction, for the search where that is
    least and for the one where it is most.
    """
    found = searches(frame)
    found = found[found["settled"]]
    if found.empty:
        return found

    found = found.assign(over_minimum=found["start_mb"] / found["minimum_mb"])
    ranges = found.groupby(PAIR).agg(
        searches=("minimum_mb", "size"),
        lowest_mb=("minimum_mb", "min"),
        highest_mb=("minimum_mb", "max"),
        start_mb=("start_mb", "median"),
        closest=("over_minimum", "min"),
        farthest=("over_minimum", "max"),
    )

    return style.pairs_in_order(found, frame).join(ranges, on=PAIR)


def heaps_tried(frame: pd.DataFrame) -> pd.DataFrame:
    """Per trace and hosts: each heap that a run of a settled search had, once for every way such a run ended."""
    runs = runs_of_searches(frame)
    runs = runs[runs["settled"]]

    return runs[[*PAIR, "heap_mb", "exit_reason"]].drop_duplicates()


def render(data: Dataset, out: Path) -> Path | None:
    rows = search_rows(data.measurements)
    if rows.empty:
        return None

    tried = heaps_tried(data.measurements)
    fig, ax = style.new_figure(style.DOUBLE, 0.9 + ROW_HEIGHT * len(rows))

    for y, row in rows.iterrows():
        mine = tried[(tried["trace"] == row["trace"]) & (tried["hosts"] == row["hosts"])]
        ax.plot([mine["heap_mb"].min(), mine["heap_mb"].max()], [y, y], color=style.GUIDE, linewidth=0.8, zorder=0)

        # The heaps that were too small sit just under the row's line, so that a heap with both endings shows both
        for ending, heaps in mine.groupby("exit_reason"):
            marks, _ = RUNS.get(ending, OTHER)
            offset = 0 if ending == FINISHED else 0.22
            ax.plot(heaps["heap_mb"], [y + offset] * len(heaps), linestyle="", **marks)

        ax.plot([row["lowest_mb"], row["highest_mb"]], [y, y], zorder=3, **MINIMUMS)
        ax.plot([row["lowest_mb"], row["highest_mb"]], [y, y], linestyle="", zorder=4, **MINIMUM_END)
        ax.plot([row["start_mb"]], [y], linestyle="", zorder=3, **PREDICTION)

        numbers = (
            span(row["lowest_mb"], row["highest_mb"], "{:,.0f}", " MiB"),
            span(row["closest"], row["farthest"], "{:.1f}", "×"),
            f"{row['searches']}",
        )
        for end, text in zip(COLUMN_ENDS, numbers):
            style.beside(ax, end, y, text)

    for end, header in zip(COLUMN_ENDS, HEADERS):
        style.beside(ax, end, -0.6, header, color=style.MUTED, va="bottom")

    heap_axis(ax)
    ax.set_xlabel("Maximum heap")

    ax.set_yticks(range(len(rows)), rows["label"])
    ax.set_ylim(len(rows) - 0.4, -0.8)
    ax.tick_params(axis="y", length=0)
    ax.spines["left"].set_visible(False)

    endings = set(tried["exit_reason"])
    handles = [
        Line2D([], [], linestyle="", label=label, **marks)
        for ending, (marks, label) in RUNS.items()
        if ending in endings
    ]
    if endings - set(RUNS):
        handles.append(Line2D([], [], linestyle="", label=OTHER[1], **OTHER[0]))
    handles += [
        Line2D([], [], linestyle="", label="logged minimums, from the lowest to the highest", **MINIMUM_END),
        Line2D([], [], linestyle="", label="prediction, where the searches start", **PREDICTION),
    ]
    fig.legend(handles=handles, loc="outside lower center", ncol=2)

    return style.save(fig, out, NAME)


def span(low: float, high: float, pattern: str, unit: str) -> str:
    """One number where both ends read the same, and both ends where they do not."""
    low, high = pattern.format(low), pattern.format(high)
    return f"{low}{unit}" if low == high else f"{low}–{high}{unit}"
