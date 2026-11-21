"""The memory a run holds against the maximum heap it was given: resident memory and heap after collection.

A run's need does not change with its heap. Where the lines climb with the heap, the JVM fills the room it gets, and
a peak measured under a roomy heap overstates the need. A search's logged minimum is drawn as the need where the
directory holds one.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D

from .. import style
from ..data import FINISHED, Dataset
from ..search import searches
from .heap import heap_axis

NAME = "memory"

PANELS = (("rss_peak_mb", "Resident memory, peak"), ("heap_after_gc_peak_mb", "Heap after collection, peak"))

BAND_ALPHA = 0.15


def memory_by_heap(frame: pd.DataFrame) -> pd.DataFrame:
    """Per trace and heap: the median and the range of both peaks over the finished runs of that trace and heap.

    Only traces measured under at least two heaps are kept: with one heap there is nothing to climb.
    """
    finished = frame[frame["exit_reason"] == FINISHED]
    finished = finished[finished.groupby("trace")["heap_mb"].transform("nunique") > 1]

    columns = [column for column, _ in PANELS]
    table = finished.groupby(["trace", "heap_mb"])[columns].agg(["median", "min", "max"])
    table.columns = [f"{column}_{statistic}" for column, statistic in table.columns]

    return table.reset_index()


def minimum_by_trace(frame: pd.DataFrame) -> pd.Series:
    """The median minimum each trace's settled searches logged; empty when the directory holds no search."""
    found = searches(frame)
    return found[found["settled"]].groupby("trace")["minimum_mb"].median()


def render(data: Dataset, out: Path) -> Path | None:
    table = memory_by_heap(data.measurements)
    if table.empty:
        return None

    minimums = minimum_by_trace(data.measurements)
    traces = [trace for trace in style.trace_order(data.measurements) if trace in set(table["trace"])]
    colors = style.trace_colors(style.trace_order(data.measurements))
    fig, axes = style.new_figure(style.DOUBLE, 2.6, ncols=2, sharex=True, sharey=True)

    heaps = table["heap_mb"]
    edges = [heaps.min() / 1.2, heaps.max() * 1.2]

    for ax, (column, label), letter in zip(axes, PANELS, "AB"):
        ax.plot(edges, edges, color=style.INK, linestyle="--", linewidth=0.8)

        for trace in traces:
            rows = table[table["trace"] == trace]
            color = colors[trace]

            ax.fill_between(
                rows["heap_mb"],
                rows[f"{column}_min"],
                rows[f"{column}_max"],
                color=color,
                alpha=BAND_ALPHA,
                linewidth=0,
            )
            ax.plot(rows["heap_mb"], rows[f"{column}_median"], color=color, marker="o", markersize=3)

            # The need, drawn under the trace's own heaps only, so that it does not cross the other traces
            if trace in minimums:
                span = [rows["heap_mb"].min() / 1.15, rows["heap_mb"].max() * 1.15]
                ax.plot(span, [minimums[trace]] * 2, color=color, linestyle=":", linewidth=1.2)

        heap_axis(ax, "x")
        heap_axis(ax, "y")
        ax.set_xlim(edges)
        ax.set_xlabel("Maximum heap")
        style.panel(ax, letter, label)

    handles = [Line2D([], [], color=colors[trace], marker="o", markersize=3, label=trace) for trace in traces]
    handles.append(Line2D([], [], color=style.INK, linestyle="--", linewidth=0.8, label="equal to the maximum heap"))
    if not minimums.empty:
        handles.append(Line2D([], [], color=style.MUTED, linestyle=":", label="logged minimum"))
    fig.legend(handles=handles, loc="outside lower center", ncol=min(len(handles), 4))

    return style.save(fig, out, NAME)
