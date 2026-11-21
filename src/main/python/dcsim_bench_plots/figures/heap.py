"""Garbage-collection pauses and wall time under each maximum heap, per trace.

A smaller heap first costs collections, then the run itself.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D
from matplotlib.ticker import FuncFormatter, LogLocator, NullLocator

from .. import style
from ..data import FINISHED, KILLED, OUT_OF_MEMORY, Dataset, axis

NAME = "heap"

MB_PER_GB = 1024

PANELS = (("gc_pause_s", "GC pauses [s]"), ("wall_s", "Wall time [s]"))

# How a run is drawn, by the way it ended: only the finished runs of a trace are joined by its line
MARKS = {
    FINISHED: {"marker": "o"},
    OUT_OF_MEMORY: {"marker": "x", "markersize": 5, "linestyle": ""},
    KILLED: {"marker": "^", "markerfacecolor": "none", "linestyle": ""},
}

STOPPED = ((OUT_OF_MEMORY, "ran out of memory"), (KILLED, style.KILLED_LABEL))

# The share of a panel's height kept free above the largest value, where the panel's caption sits
HEADROOM = 0.3


def time_by_heap(frame: pd.DataFrame) -> pd.DataFrame:
    """Per trace, the runs along the heap axis that finished, ran out of memory or were killed at the time limit.

    They are ordered from the smallest heap to the largest. Only a finished run has a pause time.
    """
    points = axis(frame, "heap_mb")
    points = points[points["exit_reason"].isin(list(MARKS))]
    table = points.assign(gc_pause_s=points["gc_pause_s"].where(points["exit_reason"] == FINISHED))

    return table[["trace", "heap_mb", "gc_pause_s", "wall_s", "exit_reason"]].sort_values(["trace", "heap_mb"])


def heap_label(heap_mb: float) -> str:
    """256 reads as 256M and 4096 as 4G."""
    if heap_mb < MB_PER_GB:
        return f"{heap_mb:g}M"

    return f"{heap_mb / MB_PER_GB:.3g}G"


def heap_axis(ax, which: str = "x", labels: int = 24) -> None:
    """A logarithmic axis of memory sizes, labelled at powers of two: each one, or every other one past `labels`."""
    (ax.set_xscale if which == "x" else ax.set_yscale)("log", base=2)
    axis = ax.xaxis if which == "x" else ax.yaxis

    axis.set_major_locator(LogLocator(base=2, subs=(1.0,), numticks=labels))
    axis.set_minor_locator(NullLocator())
    axis.set_major_formatter(FuncFormatter(lambda heap, _: heap_label(heap)))


def render(data: Dataset, out: Path) -> Path | None:
    table = time_by_heap(data.measurements)
    heaps = sorted(table["heap_mb"].unique())
    if len(heaps) < 2:
        return None

    traces = [trace for trace in style.trace_order(data.measurements) if trace in set(table["trace"])]
    colors = style.trace_colors(style.trace_order(data.measurements))
    fig, axes = style.new_figure(style.COLUMN, 2.2, ncols=2, sharex=True)

    for ax, (column, label), letter in zip(axes, PANELS, "AB"):
        drawn = table.dropna(subset=[column])

        # A value near zero sits on the axis line, where clipping would cut its marker in half
        for (trace, ending), runs in drawn.groupby(["trace", "exit_reason"]):
            ax.plot(runs["heap_mb"], runs[column], color=colors[trace], clip_on=False, **MARKS[ending])

        # A panel is a third of a column wide, too narrow for a label at every power of two
        heap_axis(ax, labels=5)
        ax.set_xlabel("Maximum heap")

        # A run without collections paused for zero seconds, which a logarithmic axis has no place for
        if (drawn[column] == 0).any():
            style.linear_axis(ax, "y")
        else:
            style.scale(ax, "y", drawn[column])

        if ax.get_yscale() == "linear":
            ax.set_ylim(0, ax.get_ylim()[1] * (1 + HEADROOM))
        else:
            ax.margins(y=HEADROOM)

        style.panel(ax, letter, label)

    handles = [Line2D([], [], color=colors[trace], label=trace, **MARKS[FINISHED]) for trace in traces]
    handles += [
        Line2D([], [], color=style.INK, label=label, **MARKS[ending])
        for ending, label in STOPPED
        if (table["exit_reason"] == ending).any()
    ]
    fig.legend(handles=handles, loc="outside lower center", ncol=2)

    return style.save(fig, out, NAME)
