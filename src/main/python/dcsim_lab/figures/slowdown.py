from __future__ import annotations

import pandas as pd
from matplotlib.figure import Figure
from matplotlib.lines import Line2D
from matplotlib.patches import Patch
from matplotlib.ticker import FuncFormatter, MultipleLocator

from .. import style
from ..experiments import MIN_MEMORY
from ..results import FINISHED, OUT_OF_MEMORY, SEARCH, runs_of_searches
from ..study import HeapStudy

NAME = "slowdown"
PARTS = (MIN_MEMORY.name,)

PAIR = ["trace", "hosts"]

ENDINGS = [FINISHED, OUT_OF_MEMORY]

HEAP_STEP_OVER_MINIMUM = 0.05

LARGEST_HEAP_OVER_MINIMUM = 1.5

SLOWDOWN_THAT_IS_NAMED = 1.5

PROVISIONING = {("borg_week", 500): "under-provisioned", ("borg_week", 1534): "well-provisioned"}

BAND_QUANTILES = (0.1, 0.9)
BAND_LABEL = "{:.0f}th–{:.0f}th percentile".format(*(100 * quantile for quantile in BAND_QUANTILES))
BAND_ALPHA = 0.18

LOWEST_RATIO_SHOWN = 0.8


def costs(frame: pd.DataFrame) -> pd.DataFrame:
    runs = runs_of_searches(frame)
    runs = runs[runs["settled"] & runs["exit_reason"].isin(ENDINGS)]

    finished = runs[runs["exit_reason"] == FINISHED]
    roomiest = finished.loc[finished.groupby(SEARCH)["heap_mb"].idxmax(), [*SEARCH, "wall_s"]]
    smallest = finished.groupby(SEARCH)["heap_mb"].min().rename("smallest_mb").reset_index()
    runs = runs.merge(roomiest, on=SEARCH, suffixes=("", "_roomiest")).merge(smallest, on=SEARCH)

    return runs.assign(
        wall_ratio=runs["wall_s"] / runs["wall_s_roomiest"],
        heap_vs_smallest=runs["heap_mb"] / runs["smallest_mb"],
    ).sort_values([*SEARCH, "heap_mb"])


def typical_costs(table: pd.DataFrame) -> pd.DataFrame:
    finished = table[table["exit_reason"] == FINISHED]
    finished = finished.assign(step=(finished["heap_vs_smallest"] / HEAP_STEP_OVER_MINIMUM).round() * HEAP_STEP_OVER_MINIMUM)
    finished = finished[finished["step"] <= LARGEST_HEAP_OVER_MINIMUM + HEAP_STEP_OVER_MINIMUM / 2]

    slowdowns = finished.groupby([*PAIR, "step"])["wall_ratio"]
    steps = pd.DataFrame(
        {
            "searches": slowdowns.size(),
            "median": slowdowns.median(),
            "low": slowdowns.quantile(BAND_QUANTILES[0]),
            "high": slowdowns.quantile(BAND_QUANTILES[1]),
        }
    )

    all_searches = finished.drop_duplicates(SEARCH).groupby(PAIR).size().rename("all_searches")
    steps = steps.reset_index().join(all_searches, on=PAIR)

    return steps[steps["searches"] * 2 >= steps["all_searches"]].drop(columns="all_searches")


def named_pairs(steps: pd.DataFrame) -> list[tuple[str, int]]:
    worst = steps.groupby("trace")["median"].max()
    slowed = worst[worst >= SLOWDOWN_THAT_IS_NAMED].index

    pairs = steps[steps["trace"].isin(slowed)][PAIR].drop_duplicates()
    return list(pairs.itertuples(index=False, name=None))


def label(trace: str, hosts: int) -> str:
    return f"{style.trace_kind(trace)}, {PROVISIONING.get((trace, hosts), style.hosts_label(hosts))}"


def render(study: HeapStudy) -> Figure | None:
    table = costs(study.store.measurements(MIN_MEMORY.name))
    if table.empty:
        return None

    steps = typical_costs(table)
    colors = dict(zip(named_pairs(steps), style.PALETTE))
    fig, ax = style.new_figure(style.COLUMN, 2.5)

    ax.axhline(1, color=style.GUIDE, linewidth=0.8, zorder=0)

    for pair, medians in steps.groupby(PAIR):
        if pair not in colors:
            ax.plot(medians["step"], medians["median"], color=style.MUTED, linewidth=0.8, zorder=1)
            continue

        ax.fill_between(medians["step"], medians["low"], medians["high"], color=colors[pair], alpha=BAND_ALPHA, linewidth=0, zorder=2)
        ax.plot(medians["step"], medians["median"], color=colors[pair], marker="o", markersize=2.5, zorder=3)

    ax.xaxis.set_major_locator(MultipleLocator(2 * HEAP_STEP_OVER_MINIMUM))
    ax.xaxis.set_major_formatter(FuncFormatter(lambda multiple, _: f"{multiple:g}×"))
    ax.set_xlim(1 - HEAP_STEP_OVER_MINIMUM / 2, LARGEST_HEAP_OVER_MINIMUM + HEAP_STEP_OVER_MINIMUM / 2)
    ax.set_xlabel("Allocated memory ÷ minimum required memory")

    style.linear_axis(ax, "y", "×")
    ax.set_ylim(LOWEST_RATIO_SHOWN, steps["high"].max() * 1.15)
    ax.set_ylabel("Wall time ÷\nwall time with the most memory")

    handles = [Line2D([], [], color=color, marker="o", markersize=2.5, label=label(*pair)) for pair, color in colors.items()]
    handles.append(Line2D([], [], color=style.MUTED, linewidth=0.8, label="Other traces"))
    if colors:
        handles.append(Patch(color=style.MUTED, alpha=2 * BAND_ALPHA, linewidth=0, label=BAND_LABEL))
    ax.legend(handles=handles, loc="upper right")

    return fig
