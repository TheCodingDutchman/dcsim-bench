from __future__ import annotations

import math
from typing import NamedTuple

import pandas as pd
from matplotlib.figure import Figure
from matplotlib.lines import Line2D
from matplotlib.patches import Patch
from matplotlib.ticker import MultipleLocator

from .. import style
from ..experiments import JOBS_AT_ONCE, TEST_FAILURES, WEB_DISPATCH_LARGE
from ..results import NO_TABLES, Dispatched
from ..study import HeapStudy

NAME = "packing"
PARTS = (WEB_DISPATCH_LARGE.name, TEST_FAILURES.name)

SECONDS_PER_MINUTE = 60
CPUS_OF_A_NODE = 32

# Mirrors requestMb and planExecutions in Packing.kt of opendc-web, with the settings of the server that ran the dispatch.
LAUNCHER_MB = 192
JVM_BASELINE_MB = 600
HEAP_HEADROOM = 1.1

PAIR = ["trace", "hosts"]

FITTED = style.EFFICIENT_LOADER
CURRENT = style.STANDARD_LOADER
COMPUTED_ALPHA = 0.45

BAR_THICKNESS = 0.36
RUNS_BETWEEN_TICKS = 4


class Slot(NamedTuple):
    cores: int
    memory_mb: float

    def runs_without_a_table_that_fit(self, estimate_mb: float) -> int:
        by_memory = (self.memory_mb - LAUNCHER_MB) // run_mb(estimate_mb)
        return int(min(by_memory, self.cores))


def run_mb(estimate_mb: float) -> int:
    return JVM_BASELINE_MB + math.ceil(HEAP_HEADROOM * estimate_mb)


def nodes_in_use(dispatched: Dispatched) -> pd.DataFrame:
    capacity = dispatched.capacity.sort_values("time")
    submitted = dispatched.experiments["submitted_at"].min()

    return pd.DataFrame(
        {
            "minute": (capacity["time"] - submitted).dt.total_seconds() / SECONDS_PER_MINUTE,
            "nodes": capacity["allocated_cores"] / CPUS_OF_A_NODE,
        }
    ).reset_index(drop=True)


def runs_on_a_node(dispatched: Dispatched, alone: pd.DataFrame) -> pd.DataFrame:
    refuse_another_packing_rule(dispatched)

    slot = Slot(int(dispatched.capacity["slot_cores"].iloc[0]), float(dispatched.capacity["slot_memory_mb"].iloc[0]))
    of_the_current_model = alone.groupby(PAIR)["predicted_heap_mb"].first()

    runs = dispatched.attempts.sort_values("attempt").drop_duplicates(["experiment", "point"], keep="last")
    runs = runs[runs["tables"] == NO_TABLES]
    runs = runs.join(dispatched.executions.set_index("execution_id")["units"], on="execution_id").join(of_the_current_model, on=PAIR)

    unknown = int(runs["predicted_heap_mb"].isna().sum())
    if unknown:
        raise ValueError(f"{unknown} of the {len(runs)} runs of the dispatch have no prediction of the current model.")

    rows = []
    for trace, of_the_trace in runs.groupby("trace", sort=False):
        fitted = of_the_trace.groupby("hosts")["units"].median()
        estimates = of_the_trace.groupby("hosts")["predicted_heap_mb"].first()
        current = [slot.runs_without_a_table_that_fit(estimate) for estimate in estimates]

        rows.append(
            {
                "trace": trace,
                "fitted_low": fitted.min(),
                "fitted_high": fitted.max(),
                "current_low": min(current),
                "current_high": max(current),
                "core_limit": slot.cores,
            }
        )

    return pd.DataFrame(rows)


def refuse_another_packing_rule(dispatched: Dispatched) -> None:
    of_its_runs = dispatched.attempts["estimated_peak_memory_mb"].map(run_mb).groupby(dispatched.attempts["execution_id"]).sum()
    requested = dispatched.executions.set_index("execution_id")["memory_request_mb"]

    others = int((requested != LAUNCHER_MB + of_its_runs.reindex(requested.index)).sum())
    if others:
        raise ValueError(
            f"{others} of the {len(requested)} executions asked for another amount of memory than the packing rule of this "
            "figure gives: the server packed with other settings."
        )


def spelled(low: float, high: float) -> str:
    return f"{low:g}" if low == high else f"{low:g}–{high:g}"


def render(study: HeapStudy) -> Figure | None:
    dispatched = study.store.dispatched(WEB_DISPATCH_LARGE.name)
    if dispatched.executions.empty or dispatched.capacity.empty:
        raise ValueError("The executions and the capacity of the platform are written only for an administrator's dispatch.")

    busy = nodes_in_use(dispatched)
    packed = runs_on_a_node(dispatched, study.store.measurements(TEST_FAILURES.name))
    if packed.empty:
        return None

    fig, (nodes, runs) = style.new_figure(style.COLUMN, 2.1 + 0.5 * len(packed), nrows=2, height_ratios=[1, 0.42 * len(packed)])

    nodes.fill_between(busy["minute"], busy["nodes"], step="post", color=style.BAND)
    nodes.step(busy["minute"], busy["nodes"], where="post", color=style.INK, linewidth=1.0)
    nodes.axhline(JOBS_AT_ONCE, color=style.MUTED, linewidth=0.8, linestyle="--")
    nodes.set_xlim(0, busy["minute"].max() * 1.01)
    nodes.set_ylim(0, max(JOBS_AT_ONCE, busy["nodes"].max()) * 1.15)
    nodes.set_xlabel("Minutes since the submission")
    nodes.set_ylabel("Nodes in use")
    nodes.legend(handles=[Line2D([], [], color=style.MUTED, linewidth=0.8, linestyle="--", label="Job limit")], loc="center right")
    nodes.set_title("A", loc="left", fontsize=8, fontweight="bold")

    for row, of_a_trace in packed.iterrows():
        for offset, model, color, alpha in ((-0.5, "fitted", FITTED, 1.0), (0.5, "current", CURRENT, COMPUTED_ALPHA)):
            y = row + offset * BAR_THICKNESS
            low, high = of_a_trace[f"{model}_low"], of_a_trace[f"{model}_high"]

            runs.barh(y, high, height=BAR_THICKNESS, color=color, alpha=alpha, linewidth=0, zorder=2)
            runs.annotate(spelled(low, high), (high, y), xytext=(3, 0), textcoords="offset points", va="center", fontsize=6.5)

        limit = of_a_trace["core_limit"]
        runs.plot([limit, limit], [row - BAR_THICKNESS, row + BAR_THICKNESS], color=style.INK, linewidth=1.0, zorder=3)

    runs.set_yticks(range(len(packed)), [style.trace_kind(trace) for trace in packed["trace"]])
    runs.set_ylim(len(packed) - 0.5, -0.5)
    runs.tick_params(axis="y", length=0)
    runs.set_xlim(0, packed["core_limit"].max() * 1.2)
    runs.xaxis.set_major_locator(MultipleLocator(RUNS_BETWEEN_TICKS))
    runs.grid(axis="x", color=style.GUIDE, linewidth=0.5, zorder=0)
    runs.set_xlabel("Runs on a node")
    runs.set_title("B", loc="left", fontsize=8, fontweight="bold")

    handles = [
        Patch(color=FITTED, label="Proposed model"),
        Patch(color=CURRENT, alpha=COMPUTED_ALPHA, label="Old model"),
        Line2D([], [], color=style.INK, linewidth=1.0, marker="|", markersize=6, linestyle="", label="Core limit"),
    ]
    fig.legend(handles=handles, loc="outside lower center", ncol=2)

    return fig
