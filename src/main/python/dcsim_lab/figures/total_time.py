from __future__ import annotations

import pandas as pd
from matplotlib.figure import Figure
from matplotlib.lines import Line2D
from matplotlib.patches import Patch

from .. import style
from ..experiments import TEST_FAILURES, WEB_DISPATCH_LARGE
from ..results import FINISHED, NO_TABLES, Dispatched
from ..study import HeapStudy

NAME = "total-time"
PARTS = (WEB_DISPATCH_LARGE.name, TEST_FAILURES.name)

SCENARIO = ["trace", "hosts", "failure_model"]
SPREAD = ["mean", "min", "max"]

SECONDS_PER_HOUR = 3600
MINUTES_PER_HOUR = 60

SEQUENTIAL = "Sequential"
DISPATCHER = "Dispatcher"

MEASURED = style.PALETTE[0]
ESTIMATED = "#c8c8c8"


def hours(dispatched: Dispatched, alone: pd.DataFrame) -> pd.DataFrame:
    one_after_another = seconds_alone(dispatched, alone)[SPREAD].sum() / SECONDS_PER_HOUR
    stored = dispatched.executions["settled_at"].max() - dispatched.experiments["submitted_at"].min()
    through_the_server = stored.total_seconds() / SECONDS_PER_HOUR

    return pd.DataFrame(
        {
            "hours": [one_after_another["mean"], through_the_server],
            "low": [one_after_another["min"], through_the_server],
            "high": [one_after_another["max"], through_the_server],
        },
        index=[SEQUENTIAL, DISPATCHER],
    )


def seconds_alone(dispatched: Dispatched, alone: pd.DataFrame) -> pd.DataFrame:
    runs = dispatched.attempts.drop_duplicates(["experiment", "point"])
    without_tables = alone[(alone["exit_reason"] == FINISHED) & (alone["tables"] == NO_TABLES)]
    of_a_scenario = without_tables.groupby(SCENARIO)["wall_s"].agg(SPREAD)

    timed = runs.join(of_a_scenario, on=SCENARIO)
    never_alone = int(timed["mean"].isna().sum())
    if never_alone:
        raise ValueError(f"{never_alone} of the {len(runs)} runs of the dispatch were not measured alone, under any seed.")

    return timed


def duration(hours: float) -> str:
    return f"{hours:.0f} h" if hours >= 1 else f"{hours * MINUTES_PER_HOUR:.0f} min"


def render(study: HeapStudy) -> Figure | None:
    dispatched = study.store.dispatched(WEB_DISPATCH_LARGE.name)
    if dispatched.executions.empty:
        raise ValueError("The executions of the platform are written only for an administrator's dispatch.")

    table = hours(dispatched, study.store.measurements(TEST_FAILURES.name))
    runs = len(dispatched.attempts.drop_duplicates(["experiment", "point"]))
    colors = [ESTIMATED, MEASURED]
    fig, ax = style.new_figure(style.COLUMN, 1.5)

    ax.barh(range(len(table)), table["hours"], height=0.55, color=colors, linewidth=0, zorder=2)

    sequential = table.loc[SEQUENTIAL]
    ax.errorbar(
        sequential["hours"],
        0,
        xerr=[[sequential["hours"] - sequential["low"]], [sequential["high"] - sequential["hours"]]],
        fmt="none",
        ecolor=style.INK,
        elinewidth=0.7,
        capsize=2.5,
        capthick=0.7,
        zorder=3,
    )

    for row, (name, bar) in enumerate(table.iterrows()):
        ax.annotate(duration(bar["hours"]), (bar["high"], row), xytext=(4, 0), textcoords="offset points", va="center", fontsize=7)

    ax.set_yticks(range(len(table)), table.index)
    ax.set_ylim(len(table) - 0.5, -0.5)
    ax.tick_params(axis="y", length=0)
    ax.set_xlim(0, table["high"].max() * 1.15)
    ax.grid(axis="x", color=style.GUIDE, linewidth=0.5, zorder=0)
    ax.set_xlabel(f"Time for {runs:,} simulations [h]")

    handles = [
        Patch(color=MEASURED, label="Measured"),
        Patch(color=ESTIMATED, label="Estimated"),
        Line2D([], [], color=style.INK, linewidth=0.7, marker="|", markersize=5, label="Seed range"),
    ]
    ax.legend(handles=handles, loc="lower right")

    return fig
