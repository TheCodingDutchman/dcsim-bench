"""Resident memory and heap after collection over one run per trace: when the memory is made."""

from __future__ import annotations

from math import ceil
from pathlib import Path
from string import ascii_uppercase

import pandas as pd

from .. import style
from ..data import FINISHED, Dataset, reference_points

NAME = "timeline"

RESIDENT = "rss"
HEAP = "heap_after_gc"
COLUMNS = 3

# The room above the highest line, for the name of the panel
HEADROOM = 1.2


def reference_timelines(data: Dataset) -> dict[str, pd.DataFrame]:
    """The timeline of each trace's reference point, when the profiler wrote one."""
    reference = reference_points(data.measurements)
    return {
        row.trace: data.timelines[f"{row.point}-{row.repeat}"]
        for row in reference.itertuples()
        if f"{row.point}-{row.repeat}" in data.timelines
    }


def killed_references(data: Dataset) -> set[str]:
    """The traces whose reference run did not finish, so their timeline stops where the run was killed."""
    reference = reference_points(data.measurements)
    return set(reference.loc[reference["exit_reason"] != FINISHED, "trace"])


def without_exit_sample(series: pd.DataFrame) -> pd.DataFrame:
    """The sampler's last reading can land after the process is gone and read as zero; it is no measurement."""
    exited = (series["kind"] == RESIDENT) & (series["mb"] == 0)
    return series[~exited]


def render(data: Dataset, out: Path) -> Path | None:
    series = reference_timelines(data)
    if not series:
        return None

    traces = [trace for trace in style.trace_order(data.measurements) if trace in series]
    colors = style.trace_colors(style.trace_order(data.measurements))
    killed = killed_references(data)

    ncols = min(COLUMNS, len(traces))
    nrows = ceil(len(traces) / ncols)
    width = style.DOUBLE if ncols > 1 else style.COLUMN
    fig, axes = style.new_figure(width, 1.5 * nrows + 0.3, ncols=ncols, nrows=nrows, squeeze=False)

    for ax, trace, letter in zip(axes.flat, traces, ascii_uppercase):
        frame = without_exit_sample(series[trace])
        resident = frame[frame["kind"] == RESIDENT]

        # Collections that overlap are recorded out of order, and a step line must not run back in time
        heap = frame[frame["kind"] == HEAP].sort_values("t_s")

        ax.plot(resident["t_s"], resident["mb"], color=style.MUTED, linewidth=1.0, label="resident")
        ax.step(heap["t_s"], heap["mb"], where="post", color=colors[trace], linewidth=1.2, label="heap after GC")

        ax.set_xlabel("Time [s]")
        ax.set_ylim(0, HEADROOM * frame["mb"].max())
        style.panel(ax, letter, f"{trace} (killed)" if trace in killed else trace)

    for ax in axes[:, 0]:
        ax.set_ylabel("Memory [MB]")

    # The grid of panels may have more cells than there are traces
    for ax in axes.flat[len(traces) :]:
        ax.set_visible(False)

    handles, labels = axes.flat[0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="outside lower center", ncol=2)

    return style.save(fig, out, NAME)
