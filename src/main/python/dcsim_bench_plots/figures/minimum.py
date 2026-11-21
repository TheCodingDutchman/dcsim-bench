"""Where each search found the minimum heap: its runs on one heap axis, the minimum it logged, and the prediction.

A search starts at the shipped prediction, so the gap between the prediction and the minimum is how far off the
prediction was.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D

from .. import style
from ..data import FINISHED, KILLED, OUT_OF_MEMORY, Dataset
from ..search import KEY, runs_of_searches, searches
from .heap import heap_axis

NAME = "minimum"

# How a run is drawn by the way it ended; any other ending counts as enough memory to the search
RUNS = {
    FINISHED: ({"marker": "o", "markersize": 3.5, "markeredgewidth": 0}, "run finished"),
    OUT_OF_MEMORY: ({"marker": "x", "markersize": 4, "markeredgewidth": 1.0}, "ran out of memory"),
    KILLED: ({"marker": "^", "markersize": 4, "markerfacecolor": "none"}, style.KILLED_LABEL),
}
OTHER = ({"marker": "o", "markersize": 4, "markerfacecolor": "none"}, "failed otherwise")

MINIMUM = {"marker": "|", "markersize": 11, "markeredgewidth": 1.6, "color": style.INK}
PREDICTION = {
    "marker": "D",
    "markersize": 6,
    "markerfacecolor": "none",
    "markeredgecolor": style.INK,
    "markeredgewidth": 0.8,
}

# The right edges of the two columns of numbers, in points to the right of the plot
COLUMN_ENDS = (44, 92)

ROW_HEIGHT = 0.22


def search_rows(frame: pd.DataFrame) -> pd.DataFrame:
    """One row per search in drawing order, from the smallest trace down, with the label it is drawn under."""
    found = searches(frame)
    if found.empty:
        return found

    order = {trace: index for index, trace in enumerate(style.trace_order(frame))}
    found = found.assign(order=found["trace"].map(order)).sort_values(["order", "hosts", "repeat"])

    return found.assign(
        label=style.row_labels(found, KEY),
        over_minimum=found["start_mb"] / found["minimum_mb"],
    ).reset_index(drop=True)


def render(data: Dataset, out: Path) -> Path | None:
    rows = search_rows(data.measurements)
    if rows.empty:
        return None

    runs = runs_of_searches(data.measurements)
    colors = style.trace_colors(style.trace_order(data.measurements))
    fig, ax = style.new_figure(style.DOUBLE, 0.75 + ROW_HEIGHT * len(rows))

    for y, search in rows.iterrows():
        mine = runs[(runs[KEY] == search[KEY]).all(axis=1)]
        color = colors[search["trace"]]

        ax.plot([mine["heap_mb"].min(), mine["heap_mb"].max()], [y, y], color=style.GUIDE, linewidth=0.8, zorder=0)

        for ending, runs_ending in mine.groupby("exit_reason"):
            marks, _ = RUNS.get(ending, OTHER)
            ax.plot(runs_ending["heap_mb"], [y] * len(runs_ending), linestyle="", color=color, **marks)

        ax.plot([search["start_mb"]], [y], linestyle="", zorder=3, **PREDICTION)

        if search["settled"]:
            ax.plot([search["minimum_mb"]], [y], linestyle="", zorder=4, **MINIMUM)

        # The minimum in the MiB the search logged it in, so that it reads like the log line
        numbers = ("gave up", "")
        if search["settled"]:
            numbers = (f"{search['minimum_mb']} MiB", f"{search['over_minimum']:.1f}×")

        for end, text in zip(COLUMN_ENDS, numbers):
            style.beside(ax, end, y, text)

    for end, header in zip(COLUMN_ENDS, ("Minimum", "Prediction\n÷ minimum")):
        style.beside(ax, end, -0.6, header, color=style.MUTED, va="bottom")

    heap_axis(ax)
    ax.set_xlabel("Maximum heap")

    ax.set_yticks(range(len(rows)), rows["label"])
    ax.set_ylim(len(rows) - 0.5, -0.8)
    ax.tick_params(axis="y", length=0)
    ax.spines["left"].set_visible(False)

    endings = set(runs["exit_reason"])
    handles = [
        Line2D([], [], linestyle="", color=style.MUTED, label=label, **marks)
        for ending, (marks, label) in RUNS.items()
        if ending in endings
    ]
    if endings - set(RUNS):
        handles.append(Line2D([], [], linestyle="", color=style.MUTED, label=OTHER[1], **OTHER[0]))
    handles += [
        Line2D([], [], linestyle="", label="logged minimum", **MINIMUM),
        Line2D([], [], linestyle="", label="prediction, where the search starts", **PREDICTION),
    ]
    fig.legend(handles=handles, loc="outside lower center", ncol=2)

    return style.save(fig, out, NAME)
