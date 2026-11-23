"""What a heap close to the minimum costs: wall time and CPU time against the heap, per trace and number of hosts.

Both times are relative to the run under the largest heap of the same search, and the heap is a multiple of the
smallest heap under which a run of that search finished. A line is the median over the searches of a trace and
number of hosts. A trace that the heap slows down has a colour, and its band holds the middle 80% of the searches.
A collector working on cores the simulation leaves idle shows up in the CPU time long before it shows up in the
wall time.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D
from matplotlib.ticker import FuncFormatter, MultipleLocator

from .. import style
from ..data import FINISHED, OUT_OF_MEMORY, Dataset
from ..search import KEY, runs_of_searches

NAME = "slowdown"

PAIR = ["trace", "hosts"]

PANELS = (("wall_ratio", "Wall time"), ("cpu_ratio", "CPU time"))

ENDINGS = [FINISHED, OUT_OF_MEMORY]

# Heaps are gathered into steps this wide, the size of the steps a search rises in above its minimum
STEP = 0.05

# The heaps the figure spans: beyond them a search has only the run it is compared with
FARTHEST = 1.5

# A trace gets a colour once the median of one of its steps is this much above the roomiest run
SLOWED = 1.2

# The band of a coloured trace runs between these quantiles of its searches
BAND = (0.1, 0.9)
BAND_ALPHA = 0.18

# A line that starts this far up is told apart from the other line of its trace by its number of hosts
NAMED = 1.5

BOTTOM = 0.8


def costs(frame: pd.DataFrame) -> pd.DataFrame:
    """The finished and out-of-memory runs of every settled search, with their times over its roomiest finished run.

    `heap_vs_smallest` is the heap as a multiple of the smallest heap under which a run of the search finished.
    """
    runs = runs_of_searches(frame)
    runs = runs[runs["settled"] & runs["exit_reason"].isin(ENDINGS)]

    finished = runs[runs["exit_reason"] == FINISHED]
    roomiest = finished.loc[finished.groupby(KEY)["heap_mb"].idxmax(), [*KEY, "wall_s", "cpu_total_s"]]
    smallest = finished.groupby(KEY)["heap_mb"].min().rename("smallest_mb").reset_index()
    runs = runs.merge(roomiest, on=KEY, suffixes=("", "_roomiest")).merge(smallest, on=KEY)

    return runs.assign(
        wall_ratio=runs["wall_s"] / runs["wall_s_roomiest"],
        cpu_ratio=runs["cpu_total_s"] / runs["cpu_total_s_roomiest"],
        heap_vs_smallest=runs["heap_mb"] / runs["smallest_mb"],
    ).sort_values([*KEY, "heap_mb"])


def typical_costs(table: pd.DataFrame) -> pd.DataFrame:
    """Per trace, hosts and step of the heap: the median and the band of both ratios over the searches.

    Only finished runs up to `FARTHEST` times the smallest heap count. A step that fewer than half of the searches
    of a trace and hosts reached is left out, because the median of a few searches says little about the others.
    """
    finished = table[table["exit_reason"] == FINISHED]
    finished = finished.assign(step=(finished["heap_vs_smallest"] / STEP).round() * STEP)
    finished = finished[finished["step"] <= FARTHEST + STEP / 2]

    grouped = finished.groupby([*PAIR, "step"])
    steps = pd.DataFrame({"searches": grouped.size()})
    for column, _ in PANELS:
        steps[f"{column}_median"] = grouped[column].median()
        steps[f"{column}_low"] = grouped[column].quantile(BAND[0])
        steps[f"{column}_high"] = grouped[column].quantile(BAND[1])

    all_searches = finished.drop_duplicates(KEY).groupby(PAIR).size().rename("all_searches")
    steps = steps.reset_index().join(all_searches, on=PAIR)

    return steps[steps["searches"] * 2 >= steps["all_searches"]].drop(columns="all_searches")


def slowed_traces(steps: pd.DataFrame) -> list[str]:
    """The traces with a step whose median wall or CPU time is `SLOWED` times that of the roomiest run, or more."""
    worst = steps[[f"{column}_median" for column, _ in PANELS]].max(axis=1)
    return sorted(set(steps.loc[worst >= SLOWED, "trace"]))


def render(data: Dataset, out: Path) -> Path | None:
    table = costs(data.measurements)
    if table.empty:
        return None

    steps = typical_costs(table)
    traces = style.trace_order(data.measurements)
    slowed = [trace for trace in traces if trace in slowed_traces(steps)]
    colors = dict(zip(slowed, style.PALETTE))
    fig, axes = style.new_figure(style.DOUBLE, 2.6, ncols=2, sharex=True)

    for ax, (column, label), letter in zip(axes, PANELS, "AB"):
        ax.axhline(1, color=style.GUIDE, linewidth=0.8, zorder=0)

        # The traces the heap leaves alone go first, so that the coloured lines lie on top of them
        for (trace, hosts), pair in steps.groupby(PAIR):
            if trace not in colors:
                ax.plot(pair["step"], pair[f"{column}_median"], color=style.MUTED, linewidth=0.8, zorder=1)

        for (trace, hosts), pair in steps.groupby(PAIR):
            if trace not in colors:
                continue

            ax.fill_between(
                pair["step"],
                pair[f"{column}_low"],
                pair[f"{column}_high"],
                color=colors[trace],
                alpha=BAND_ALPHA,
                linewidth=0,
                zorder=2,
            )
            ax.plot(pair["step"], pair[f"{column}_median"], color=colors[trace], marker="o", markersize=2.5, zorder=3)

            start = pair.iloc[0]
            if start[f"{column}_median"] >= NAMED:
                ax.annotate(
                    style.hosts_label(hosts),
                    (start["step"], start[f"{column}_median"]),
                    xytext=(5, 0),
                    textcoords="offset points",
                    fontsize=7,
                    va="center",
                    bbox={"boxstyle": "square,pad=0.1", "facecolor": "white", "edgecolor": "none", "alpha": 0.85},
                    zorder=4,
                )

        ax.xaxis.set_major_locator(MultipleLocator(2 * STEP))
        ax.xaxis.set_major_formatter(FuncFormatter(lambda multiple, _: f"{multiple:g}×"))
        ax.set_xlim(1 - STEP / 2, FARTHEST + STEP / 2)
        ax.set_xlabel("Maximum heap ÷ smallest heap that finished")

        style.linear_axis(ax, "y", "×")
        ax.set_ylim(BOTTOM, steps[f"{column}_high"].max() * 1.15)
        style.panel(ax, letter, f"{label} ÷ the run under the largest heap")

    handles = [Line2D([], [], color=colors[trace], marker="o", markersize=2.5, label=trace) for trace in slowed]
    if len(slowed) < steps["trace"].nunique():
        handles.append(Line2D([], [], color=style.MUTED, linewidth=0.8, label="the other traces"))
    fig.legend(handles=handles, loc="outside lower center", ncol=len(handles))

    return style.save(fig, out, NAME)
