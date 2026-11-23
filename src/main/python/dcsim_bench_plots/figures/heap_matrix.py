"""Wall time along the heap axis of a grid, one row per trace and number of hosts.

A cell gathers the runs of its row under one heap, whatever their other settings. Each run's wall time is first
divided by the median of the runs that share every setting with it but the heap, and the cell shows the median of
these ratios. A row that stays pale is a workload that the heap does not change. A grey cell is a heap under which
the runs failed. The columns beside the rows give the median wall time of the row's settings and its slowest run.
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

# What a run is compared within: every setting but the heap
SERIES = ["trace", *[setting for setting in SETTINGS if setting != "heap_mb"]]

# What makes a row, and a cell of it
PAIR = ["trace", "hosts"]
CELL = [*PAIR, "heap_mb"]

# One hue from pale to dark: a run as fast as its settings' median is pale, one four times slower is dark
SLOWER = LinearSegmentedColormap.from_list("slower", ["#fbeee6", "#D55E00", "#6b2f00"])
SCALE = LogNorm(vmin=1, vmax=4, clip=True)

# A cell names its ratio in grey, from the first ratio on in full ink, and from the second on in white on a dark fill
STANDS_OUT = 1.2
DARK = 2.2

FAILED_FILL = "#eeeeee"
ENDINGS = {OUT_OF_MEMORY: "OOM", KILLED: "killed"}

ROW_HEIGHT = 0.17

# The right edges of the two columns of numbers, in points to the right of the plot
COLUMN_ENDS = (44, 92)


def wall_by_heap(frame: pd.DataFrame) -> pd.DataFrame:
    """Every point measured under two heaps or more, with its wall time over the median of its finished series.

    A series is the points that differ in the heap alone. A directory that holds searches is left out: their heaps
    are steps of a search, not an axis.
    """
    if not searches(frame).empty:
        return frame.iloc[0:0]

    points = collapse_repeats(frame)
    points = points[points.groupby(SERIES)["heap_mb"].transform("nunique") > 1]
    finished = points["exit_reason"] == FINISHED

    median = points.assign(finished_wall_s=points["wall_s"].where(finished)).groupby(SERIES)["finished_wall_s"]
    points = points.assign(row_wall_s=median.transform("median"))

    return points.assign(ratio=(points["wall_s"] / points["row_wall_s"]).where(finished))


def cells(table: pd.DataFrame) -> pd.DataFrame:
    """Per trace, hosts and heap: how many points there are, how many finished, and the median of their ratios.

    `ending` is how most of the points that did not finish ended, and is missing where all of them finished.
    """
    finished = table["exit_reason"] == FINISHED
    grouped = table.assign(finished=finished, failure=table["exit_reason"].where(~finished)).groupby(CELL)

    return pd.DataFrame(
        {
            "points": grouped.size(),
            "finished": grouped["finished"].sum(),
            "ratio": grouped["ratio"].median(),
            "ending": grouped["failure"].agg(lambda endings: endings.mode().get(0)),
        }
    ).reset_index()


def rows_in_order(table: pd.DataFrame, frame: pd.DataFrame) -> pd.DataFrame:
    """One row per trace and hosts, from the smallest trace down: its label, its wall times and its slowest run.

    The wall times are the smallest and the largest median among the row's series.
    """
    series = table.drop_duplicates(SERIES).groupby(PAIR)["row_wall_s"].agg(fastest_s="min", slowest_s="max")
    slowest = table.groupby(PAIR)["ratio"].max().rename("slowest_ratio")

    return style.pairs_in_order(table, frame).join(series, on=PAIR).join(slowest, on=PAIR)


def render(data: Dataset, out: Path) -> Path | None:
    table = wall_by_heap(data.measurements)
    if table.empty:
        return None

    rows = rows_in_order(table, data.measurements)
    heaps = sorted(table["heap_mb"].unique())
    by_cell = cells(table).set_index(CELL)
    fig, ax = style.new_figure(style.DOUBLE, 1.1 + ROW_HEIGHT * len(rows))

    ratios = np.full((len(rows), len(heaps)), np.nan)
    for y, row in rows.iterrows():
        for x, heap in enumerate(heaps):
            key = (row["trace"], row["hosts"], heap)
            if key not in by_cell.index:
                cell(ax, x, y, "–", color=style.MUTED)
                continue

            runs = by_cell.loc[key]
            if runs["finished"] == 0:
                ax.add_patch(Rectangle((x - 0.5, y - 0.5), 1, 1, facecolor=FAILED_FILL, edgecolor="white", linewidth=1))
                cell(ax, x, y, ENDINGS.get(runs["ending"], "failed"), color=style.MUTED)
                continue

            ratios[y, x] = runs["ratio"]
            if runs["finished"] < runs["points"]:
                cell(ax, x, y, f"{runs['finished']} of {runs['points']}", color=ink(runs["ratio"]))
            else:
                cell(ax, x, y, f"{runs['ratio']:.2f}", color=ink(runs["ratio"]))

        for end, text in zip(COLUMN_ENDS, (wall_range(row), slowest_run(row))):
            style.beside(ax, end, y, text)

    image = ax.imshow(np.ma.masked_invalid(ratios), cmap=SLOWER, norm=SCALE, aspect="auto")
    for end, header in zip(COLUMN_ENDS, ("Median\nwall time", "Slowest\nrun")):
        style.beside(ax, end, -0.6, header, color=style.MUTED, va="bottom")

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
    bar.set_label("Wall time ÷ median wall time of the same settings under all heaps")
    bar.outline.set_visible(False)

    return style.save(fig, out, NAME)


def wall_range(row: pd.Series) -> str:
    """9 s for a row whose series take the same time, 6–12 s for one whose other settings move it."""
    if pd.isna(row["fastest_s"]):
        return "–"

    fastest, slowest = f"{row['fastest_s']:.0f}", f"{row['slowest_s']:.0f}"
    return f"{fastest} s" if fastest == slowest else f"{fastest}–{slowest} s"


def slowest_run(row: pd.Series) -> str:
    return f"{row['slowest_ratio']:.1f}×" if pd.notna(row["slowest_ratio"]) else "–"


def ink(ratio: float) -> str:
    if ratio >= DARK:
        return "white"

    return style.INK if ratio >= STANDS_OUT else style.MUTED


def cell(ax, x: int, y: int, text: str, color: str) -> None:
    ax.text(x, y, text, ha="center", va="center", fontsize=6.5, color=color)
