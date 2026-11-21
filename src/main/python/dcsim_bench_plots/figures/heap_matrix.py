"""Every run along the heap axis of a grid, one row per setting the heap was varied under.

A cell holds the run's wall time over the median of its row, so that a row that stays pale is a run the heap does
not change. Where runs fail, and the single runs that stand out from both their neighbours, show at a glance. The
column beside the rows gives each row's median wall time, which the other settings change far more than the heap.
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
import pandas as pd
from matplotlib.colors import LinearSegmentedColormap, LogNorm
from matplotlib.patches import Rectangle

from .. import style
from ..data import FINISHED, KILLED, OUT_OF_MEMORY, SETTINGS, Dataset, collapse_repeats
from ..search import searches
from .heap import heap_label

NAME = "heap-matrix"

# What makes a row: every setting but the heap
SERIES = ["trace", *[setting for setting in SETTINGS if setting != "heap_mb"]]

# One hue from pale to dark: a run as fast as its row is pale, one four times slower is dark
SLOWER = LinearSegmentedColormap.from_list("slower", ["#fbeee6", "#D55E00", "#6b2f00"])
SCALE = LogNorm(vmin=1, vmax=4, clip=True)

# From this ratio on a cell names its ratio, and from the second on in white, on the darker fill
LABELLED = 1.2
DARK = 2.2

FAILED_FILL = "#eeeeee"
ENDINGS = {OUT_OF_MEMORY: "OOM", KILLED: "killed"}

ROW_HEIGHT = 0.17
WALL_END = 40


def wall_by_heap(frame: pd.DataFrame) -> pd.DataFrame:
    """Every point of a row measured under two heaps or more, with its wall time over its row's median finished run.

    A directory that holds searches is left out: their heaps are steps of a search, not an axis.
    """
    if not searches(frame).empty:
        return frame.iloc[0:0]

    points = collapse_repeats(frame)
    points = points[points.groupby(SERIES)["heap_mb"].transform("nunique") > 1]
    finished = points["exit_reason"] == FINISHED

    median = points.assign(finished_wall_s=points["wall_s"].where(finished)).groupby(SERIES)["finished_wall_s"]
    points = points.assign(row_wall_s=median.transform("median"))

    return points.assign(ratio=(points["wall_s"] / points["row_wall_s"]).where(finished))


def rows_in_order(table: pd.DataFrame, frame: pd.DataFrame) -> pd.DataFrame:
    """One row per setting, from the smallest trace down, with the label it is drawn under."""
    order = {trace: index for index, trace in enumerate(style.trace_order(frame))}
    rows = table.drop_duplicates(SERIES)[[*SERIES, "row_wall_s"]]
    rows = rows.assign(order=rows["trace"].map(order)).sort_values(["order", *SERIES[1:]])

    return rows.assign(label=style.row_labels(rows, SERIES)).reset_index(drop=True)


def render(data: Dataset, out: Path) -> Path | None:
    table = wall_by_heap(data.measurements)
    if table.empty:
        return None

    rows = rows_in_order(table, data.measurements)
    heaps = sorted(table["heap_mb"].unique())
    cells = table.set_index([*SERIES, "heap_mb"])
    fig, ax = style.new_figure(style.DOUBLE, 1.1 + ROW_HEIGHT * len(rows))

    ratios = np.full((len(rows), len(heaps)), np.nan)
    for y, row in rows.iterrows():
        for x, heap in enumerate(heaps):
            key = (*row[SERIES], heap)
            if key not in cells.index:
                cell(ax, x, y, "–", color=style.MUTED)
                continue

            run = cells.loc[key]
            if run["exit_reason"] == FINISHED:
                ratios[y, x] = run["ratio"]
                if run["ratio"] >= LABELLED:
                    cell(ax, x, y, f"{run['ratio']:.1f}×", color="white" if run["ratio"] >= DARK else style.INK)
            else:
                ax.add_patch(Rectangle((x - 0.5, y - 0.5), 1, 1, facecolor=FAILED_FILL, edgecolor="white", linewidth=1))
                cell(ax, x, y, ENDINGS.get(run["exit_reason"], "failed"), color=style.MUTED)

        style.beside(ax, WALL_END, y, f"{row['row_wall_s']:.0f} s" if pd.notna(row["row_wall_s"]) else "–")

    image = ax.imshow(np.ma.masked_invalid(ratios), cmap=SLOWER, norm=SCALE, aspect="auto")
    style.beside(ax, WALL_END, -0.6, "Median\nwall time", color=style.MUTED, va="bottom")

    # White gaps between the cells
    ax.set_xticks(np.arange(-0.5, len(heaps)), minor=True)
    ax.set_yticks(np.arange(-0.5, len(rows)), minor=True)
    ax.grid(which="minor", color="white", linewidth=1.5)
    ax.tick_params(which="both", length=0)
    for spine in ax.spines.values():
        spine.set_visible(False)

    ax.set_xticks(range(len(heaps)), [heap_label(heap) for heap in heaps])
    ax.xaxis.tick_top()
    ax.set_xlabel("Maximum heap")
    ax.xaxis.set_label_position("top")
    ax.set_yticks(range(len(rows)), rows["label"])
    ax.set_ylim(len(rows) - 0.5, -0.5)

    bar = fig.colorbar(image, ax=ax, orientation="horizontal", location="bottom", shrink=0.4, aspect=30)
    bar.set_ticks([1, 1.5, 2, 3, 4], labels=["≤1×", "1.5×", "2×", "3×", "≥4×"])
    bar.minorticks_off()
    bar.set_label("Wall time ÷ median wall time of the row")
    bar.outline.set_visible(False)

    return style.save(fig, out, NAME)


def cell(ax, x: int, y: int, text: str, color: str) -> None:
    ax.text(x, y, text, ha="center", va="center", fontsize=6.5, color=color)
