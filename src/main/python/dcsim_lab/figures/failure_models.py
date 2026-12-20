from __future__ import annotations

import math

import numpy as np
import pandas as pd
from matplotlib.cm import ScalarMappable
from matplotlib.colors import LinearSegmentedColormap, Normalize
from matplotlib.figure import Figure

from .. import style
from ..experiments import MIN_MEMORY
from ..prefabs import HOURS_BETWEEN_FAILURES, from_rarest
from ..results import NO_TABLES, need_of_each_search, on_reference_hosts
from ..study import HeapStudy

NAME = "failure-models"
PARTS = (MIN_MEMORY.name,)

NO_FAILURES = "nofail"

SHADES = LinearSegmentedColormap.from_list("needed memory", ["#cce3fd", "#84b9f3", "#257de0", "#1757ac", "#0e3d7e"])
GIB_BETWEEN_TICKS = 2

TILE_WIDTH = 0.84
TILE_HEIGHT = 0.78
NO_FAILURES_TILE_WIDTH = 6 - (1 - TILE_WIDTH)
FIRST_PLACE = 5.0
COLUMNS_FOR_THE_RANGE = 7.5
ROUND_HOURS = (1000, 100, 10)


def needs_gib(searched: pd.DataFrame) -> pd.DataFrame:
    runs = on_reference_hosts(searched)
    need = need_of_each_search(runs[runs["tables"] == NO_TABLES]).reset_index()
    by_model = need.groupby(["trace", "failure_model"])["need_mb"].min().unstack("failure_model") / style.MB_PER_GB

    examples = [trace for trace in style.EXAMPLE_TRACES if trace in by_model.index]
    searched_for_all = by_model.loc[examples].dropna(axis="columns")
    if NO_FAILURES not in searched_for_all.columns:
        return searched_for_all.iloc[:0]

    failure_models = [model for model in from_rarest(list(searched_for_all.columns)) if model != NO_FAILURES]
    return searched_for_all[[NO_FAILURES, *failure_models]].sort_values(NO_FAILURES)


def range_label(needs: pd.Series) -> str:
    low, high = needs.min(), needs.max()
    return f"{low:.1f}" if low == high else f"{low:.1f}–{high:.1f}"


def ticks_at_round_hours(failure_models: list[str], places: np.ndarray) -> dict[float, str]:
    hours = np.array([HOURS_BETWEEN_FAILURES.get(model, math.nan) for model in failure_models])
    rarer = {round_hours: int((hours > round_hours).sum()) for round_hours in ROUND_HOURS}

    return {
        places[count - 1] + 0.5: f"{round_hours:,}"
        for round_hours, count in rarer.items()
        if 0 < count < len(failure_models)
    }


def render(study: HeapStudy) -> Figure | None:
    needs = needs_gib(study.store.measurements(MIN_MEMORY.name))
    failure_models = list(needs.columns[1:])
    if needs.empty or not failure_models:
        return None

    rows = np.arange(len(needs))
    places = FIRST_PLACE + np.arange(len(failure_models))
    left, right = -NO_FAILURES_TILE_WIDTH / 2, places[-1] + TILE_WIDTH / 2
    largest = math.ceil(needs.max().max() / GIB_BETWEEN_TICKS) * GIB_BETWEEN_TICKS
    shade = ScalarMappable(Normalize(0, largest), SHADES)

    fig, ax = style.new_figure(style.DOUBLE * 0.8, 0.85 + 0.3 * len(needs))

    ax.bar(0, TILE_HEIGHT, NO_FAILURES_TILE_WIDTH, rows - TILE_HEIGHT / 2, color=shade.to_rgba(needs[NO_FAILURES]), linewidth=0)
    for row, trace in zip(rows, needs.index):
        tiles = shade.to_rgba(needs.loc[trace, failure_models])
        ax.bar(places, TILE_HEIGHT, TILE_WIDTH, row - TILE_HEIGHT / 2, color=tiles, linewidth=0)
        ax.text(right + 1, row, range_label(needs.loc[trace]), va="center", fontsize=7)

    ax.text(right + 1, len(needs) - 0.5, "Range [GiB]", va="bottom", fontsize=7, color=style.MUTED)

    ax.set_xlim(left, right + COLUMNS_FOR_THE_RANGE)
    ax.set_ylim(-0.5, len(needs) - 0.5)
    ax.set_yticks(rows, [style.paper_name(trace) for trace in needs.index])
    ax.tick_params(axis="y", length=0)
    ax.spines["left"].set_visible(False)
    ax.spines["bottom"].set_bounds(places[0] - TILE_WIDTH / 2, right)

    round_hours = ticks_at_round_hours(failure_models, places)
    ax.set_xticks(list(round_hours), list(round_hours.values()))
    ax.set_xticks([0], ["No failures"], minor=True)
    ax.tick_params(axis="x", which="minor", length=0, labelsize=7)
    ax.set_xlabel("Mean time between failures [h]", x=ax.transLimits.transform((places.mean(), 0))[0])

    scale = fig.colorbar(shade, ax=ax, ticks=range(0, largest + 1, GIB_BETWEEN_TICKS), fraction=0.035, pad=0.02, aspect=14)
    scale.outline.set_visible(False)
    scale.ax.tick_params(length=0)
    scale.set_label("Needed heap [GiB]")

    return fig
