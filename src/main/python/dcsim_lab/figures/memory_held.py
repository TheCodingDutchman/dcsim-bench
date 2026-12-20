from __future__ import annotations

from typing import NamedTuple

import numpy as np
import pandas as pd
from matplotlib.figure import Figure
from matplotlib.patches import Patch

from .. import style
from ..experiments import HEAP_SWEEP, MIN_MEMORY
from ..results import FINISHED, NO_TABLES, need_of_each_search, on_reference_hosts
from ..study import HeapStudy

NAME = "memory-held"
PARTS = (HEAP_SWEEP.name, MIN_MEMORY.name)

SPREAD = ["median", "min", "max"]

NEEDED = "#3b3a37"
HELD_UNDER_THE_SMALLER_HEAP = "#84b9f3"
HELD_UNDER_THE_LARGER_HEAP = "#257de0"

BAR_THICKNESS = 0.24
BAR_PITCH = 0.27


class Bars(NamedTuple):
    label: str
    color: str
    memory: pd.DataFrame


def needed_gib(searched: pd.DataFrame) -> pd.DataFrame:
    runs = on_reference_hosts(searched)
    need = need_of_each_search(runs[runs["tables"] == NO_TABLES]).reset_index()

    return need.groupby("trace")["need_mb"].agg(SPREAD) / style.MB_PER_GB


def held_gib(sweep: pd.DataFrame) -> pd.DataFrame:
    runs = on_reference_hosts(sweep)
    finished = runs[(runs["exit_reason"] == FINISHED) & (runs["tables"] == NO_TABLES)]

    return finished.groupby(["trace", "heap_mb"])["rss_peak_mb"].agg(SPREAD) / style.MB_PER_GB


def bars(needed: pd.DataFrame, held: pd.DataFrame) -> list[Bars]:
    measured = set(needed.index) & set(held.index.get_level_values("trace"))
    traces = needed.loc[[trace for trace in style.EXAMPLE_TRACES if trace in measured]].sort_values("median").index
    if traces.empty:
        return []

    heaps_where_all_finished = held["median"].unstack("heap_mb").loc[traces].dropna(axis="columns").columns
    smaller, larger = heaps_where_all_finished.min(), heaps_where_all_finished.max()

    return [
        Bars("Needed", NEEDED, needed.loc[traces]),
        Bars(f"Held, heap of {style.gib(smaller)}", HELD_UNDER_THE_SMALLER_HEAP, held.xs(smaller, level="heap_mb").loc[traces]),
        Bars(f"Held, heap of {style.gib(larger)}", HELD_UNDER_THE_LARGER_HEAP, held.xs(larger, level="heap_mb").loc[traces]),
    ]


def render(study: HeapStudy) -> Figure | None:
    needed = needed_gib(study.store.measurements(MIN_MEMORY.name))
    held = held_gib(study.store.measurements(HEAP_SWEEP.name))

    groups = bars(needed, held)
    if not groups:
        return None

    traces = groups[0].memory.index
    rows = np.arange(len(traces))
    middle = (len(groups) - 1) / 2
    fig, ax = style.new_figure(style.COLUMN, 0.55 + 0.42 * len(traces))

    for place, (label, color, memory) in enumerate(groups):
        ys = rows + (middle - place) * BAR_PITCH
        ax.barh(ys, memory["median"], height=BAR_THICKNESS, color=color, linewidth=0, zorder=3)

        varies = (memory["max"] > memory["min"]).to_numpy()
        spread = memory[varies]
        ax.errorbar(
            spread["median"],
            ys[varies],
            xerr=[spread["median"] - spread["min"], spread["max"] - spread["median"]],
            fmt="none",
            ecolor=style.INK,
            elinewidth=0.7,
            capsize=1.8,
            capthick=0.7,
            zorder=4,
        )

    ax.set_ylim(-0.55, len(traces) - 0.45)
    ax.set_yticks(rows, [style.paper_name(trace) for trace in traces])
    ax.tick_params(axis="y", length=0)
    ax.grid(axis="x", color=style.GUIDE, linewidth=0.5, zorder=0)
    ax.set_xlim(0, max(memory["max"].max() for label, color, memory in groups) * 1.05)
    ax.set_xlabel("Memory [GiB]")

    handles = [Patch(color=color, label=label) for label, color, memory in groups]
    ax.legend(handles=handles, loc="lower right")

    return fig
