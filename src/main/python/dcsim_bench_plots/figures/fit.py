"""How the shipped model fits: its predicted heap and time over the measured ones, per trace and number of hosts.

A mark is one setting of a whole trace. At one the prediction was exact, to the right of it the model predicted too
much, and to the left too little. The grey band marks a factor of two. The needed heap is the smallest heap that
finished where the directory holds a search, and the peak heap after collection under the smallest heap of the
setting where it holds a grid: under a roomier heap that peak also holds garbage that no collection has removed yet.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D
from matplotlib.patches import Patch
from matplotlib.ticker import FuncFormatter, LogLocator, NullLocator

from .. import style
from ..data import FINISHED, KILLED, NO_TABLES, SETTINGS, Dataset
from ..search import searches

NAME = "fit"

FACTOR = 2

BAND = "#ebebeb"

# Without output tables and with them: a light and a dark step of one blue, drawn a little above and below the row
STRIPS = ((False, "#6baed6", -0.16, "no output tables"), (True, "#08519c", 0.16, "with output tables"))
MARK = {"marker": "o", "markersize": 4.5, "markeredgecolor": "white", "markeredgewidth": 0.4, "linestyle": ""}

# Below this ratio between the largest and the smallest value, an axis is labelled at each doubling
DOUBLINGS = 100

WHOLE_TRACE = 1.0

# A setting is every run that differs in the heap and the repeat alone
SETTING = ["trace", *[setting for setting in SETTINGS if setting != "heap_mb"]]

PANELS = (("heap_ratio", "Predicted heap ÷ needed heap"), ("time_ratio", "Predicted time ÷ measured wall time"))

ROW_HEIGHT = 0.19


def predicted_over_measured(frame: pd.DataFrame) -> pd.DataFrame:
    """Each setting of a whole trace: how many times its measured time and its needed heap fit into the prediction.

    The time is the median wall time of the finished runs of the setting. A setting whose runs were all killed at the
    time limit keeps the time of the limit and is `censored`: its real ratio is lower. A setting has no heap ratio
    unless one of its runs finished.
    """
    runs = frame[frame["exit_reason"].isin([FINISHED, KILLED]) & (frame["sample_fraction"] == WHOLE_TRACE)]
    finished = runs[runs["exit_reason"] == FINISHED]

    settings = runs.groupby(SETTING, as_index=False).agg(
        predicted_seconds=("predicted_seconds", "first"),
        predicted_heap_mb=("predicted_heap_mb", "first"),
        killed_s=("wall_s", "max"),
    )
    measured = finished.groupby(SETTING)["wall_s"].median().rename("finished_s")
    settings = settings.join(measured, on=SETTING).join(needed_heap(frame, finished), on=SETTING)

    censored = settings["finished_s"].isna()
    seconds = settings["finished_s"].fillna(settings["killed_s"])

    return settings.assign(
        exporting=settings["tables"] != NO_TABLES,
        censored=censored,
        time_ratio=settings["predicted_seconds"] / seconds,
        heap_ratio=settings["predicted_heap_mb"] / settings["needed_mb"],
    ).drop(columns=["killed_s", "finished_s"])


def needed_heap(frame: pd.DataFrame, finished: pd.DataFrame) -> pd.Series:
    """Per setting, the heap that its runs say it needs: found by a search, or else left after a collection."""
    found = searches(frame)
    if not found.empty:
        return found[found["settled"]].groupby(SETTING)["finished_mb"].median().rename("needed_mb")

    tightest = finished.loc[finished.groupby(SETTING)["heap_mb"].idxmin()]
    return tightest.set_index(SETTING)["heap_after_gc_peak_mb"].rename("needed_mb")


def render(data: Dataset, out: Path) -> Path | None:
    table = predicted_over_measured(data.measurements)
    if table.dropna(subset=["heap_ratio"]).empty:
        return None

    rows = style.pairs_in_order(table, data.measurements)
    position = {(row.trace, row.hosts): y for y, row in enumerate(rows.itertuples())}
    heights = table.set_index(["trace", "hosts"]).index.map(position)
    fig, axes = style.new_figure(style.DOUBLE, 1.0 + ROW_HEIGHT * len(rows), ncols=2, sharey=True)

    for ax, (column, label), letter in zip(axes, PANELS, "AB"):
        drawn = table.assign(y=heights).dropna(subset=[column])
        low = min(drawn[column].min(), 1 / FACTOR) / 1.5
        high = max(drawn[column].max(), FACTOR) * 1.5

        ax.axvspan(1 / FACTOR, FACTOR, color=BAND, linewidth=0, zorder=0)
        ax.axvline(1, color=style.MUTED, linewidth=0.8, zorder=1)
        ax.grid(axis="y", color=style.GUIDE, linewidth=0.5, zorder=0)

        for exporting, color, offset, _ in STRIPS:
            marks = drawn[(drawn["exporting"] == exporting) & ~drawn["censored"]]
            ax.plot(marks[column], marks["y"] + offset, color=color, zorder=3, **MARK)

        killed = drawn[drawn["censored"]]
        ax.plot(
            killed[column], killed["y"], "<", markersize=5, markerfacecolor="none", markeredgecolor=style.INK, zorder=3
        )

        ratio_axis(ax, low, high)
        ax.set_xlim(low, high)
        ax.set_xlabel(label)
        ax.tick_params(axis="y", length=0)
        ax.set_title(letter, fontsize=8, fontweight="bold", loc="left")

    axes[0].set_yticks(range(len(rows)), rows["label"])
    axes[0].set_ylim(len(rows) - 0.5, -0.5)

    drawn_strips = [strip for strip in STRIPS if (table["exporting"] == strip[0]).any()]
    handles = [Line2D([], [], color=color, label=label, **MARK) for _, color, _, label in drawn_strips]
    handles.append(Patch(color=BAND, label=f"within {FACTOR}×"))
    if table["censored"].any():
        hollow_triangle = {"marker": "<", "markerfacecolor": "none", "markeredgecolor": style.INK}
        handles.append(Line2D([], [], linestyle="", label=f"{style.KILLED_LABEL}, at most", **hollow_triangle))
    fig.legend(handles=handles, loc="outside lower center", ncol=len(handles))

    return style.save(fig, out, NAME)


def ratio_axis(ax, low: float, high: float) -> None:
    """A logarithmic axis of ratios: a label per decade, or per doubling where the ratios stay within two decades."""
    if high / low >= DOUBLINGS:
        style.log_axis(ax, "x", "×")
        return

    ax.set_xscale("log", base=2)
    ax.xaxis.set_major_locator(LogLocator(base=2, subs=(1.0,), numticks=12))
    ax.xaxis.set_minor_locator(NullLocator())
    ax.xaxis.set_major_formatter(FuncFormatter(lambda ratio, _: f"{ratio:g}×"))
