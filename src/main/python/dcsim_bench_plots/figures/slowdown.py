"""What a heap close to the minimum costs: wall time and CPU time against the heap as a multiple of the minimum.

Both times are relative to the run under the largest heap of the same search, the run that started it. A collector
working on cores the simulation leaves idle shows up in the CPU time long before it shows up in the wall time.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D
from matplotlib.ticker import FixedLocator, FuncFormatter, NullLocator

from .. import style
from ..data import FINISHED, OUT_OF_MEMORY, Dataset
from ..search import KEY, runs_of_searches

NAME = "slowdown"

PANELS = (("wall_ratio", "Wall time"), ("cpu_ratio", "CPU time"))

MARKS = {
    FINISHED: {"marker": "o", "markersize": 3},
    OUT_OF_MEMORY: {"marker": "x", "markersize": 4, "linestyle": ""},
}

MULTIPLES = (0.75, 1, 1.25, 1.5, 2, 3, 4)


def costs(frame: pd.DataFrame) -> pd.DataFrame:
    """The finished and out-of-memory runs of every settled search, with their times over its roomiest finished run."""
    runs = runs_of_searches(frame)
    runs = runs[runs["settled"] & runs["exit_reason"].isin(list(MARKS))]

    finished = runs[runs["exit_reason"] == FINISHED]
    roomiest = finished.loc[finished.groupby(KEY)["heap_mb"].idxmax(), [*KEY, "wall_s", "cpu_total_s"]]
    runs = runs.merge(roomiest, on=KEY, suffixes=("", "_roomiest"))

    return runs.assign(
        wall_ratio=runs["wall_s"] / runs["wall_s_roomiest"],
        cpu_ratio=runs["cpu_total_s"] / runs["cpu_total_s_roomiest"],
    ).sort_values([*KEY, "heap_mb"])


def render(data: Dataset, out: Path) -> Path | None:
    table = costs(data.measurements)
    if table.empty:
        return None

    traces = [trace for trace in style.trace_order(data.measurements) if trace in set(table["trace"])]
    colors = style.trace_colors(style.trace_order(data.measurements))
    fig, axes = style.new_figure(style.DOUBLE, 2.4, ncols=2, sharex=True)

    for ax, (column, label), letter in zip(axes, PANELS, "AB"):
        ax.axhline(1, color=style.GUIDE, linewidth=0.8, zorder=0)
        ax.axvline(1, color=style.INK, linewidth=0.8, zorder=0)

        # One line per search through its finished runs; the runs that ran out of memory stand apart
        for key, runs in table.groupby([*KEY, "exit_reason"]):
            trace, ending = key[0], key[-1]
            ax.plot(runs["heap_vs_minimum"], runs[column], color=colors[trace], linewidth=0.9, **MARKS[ending])

        ax.set_xscale("log")
        ax.xaxis.set_major_locator(FixedLocator(MULTIPLES))
        ax.xaxis.set_minor_locator(NullLocator())
        ax.xaxis.set_major_formatter(FuncFormatter(lambda multiple, _: f"{multiple:g}×"))
        ax.set_xlabel("Maximum heap ÷ logged minimum")

        style.linear_axis(ax, "y", "×")
        ax.set_ylim(0, table[column].max() * 1.2)
        ax.annotate(
            "logged minimum",
            (1, 0),
            xycoords=("data", "axes fraction"),
            xytext=(3, 4),
            textcoords="offset points",
            fontsize=7,
            color=style.INK,
        )
        style.panel(ax, letter, f"{label} ÷ the run at the prediction")

    handles = [Line2D([], [], color=colors[trace], label=trace, **MARKS[FINISHED]) for trace in traces]
    if (table["exit_reason"] == OUT_OF_MEMORY).any():
        handles.append(Line2D([], [], color=style.INK, label="ran out of memory", **MARKS[OUT_OF_MEMORY]))
    fig.legend(handles=handles, loc="outside lower center", ncol=len(handles))

    return style.save(fig, out, NAME)
