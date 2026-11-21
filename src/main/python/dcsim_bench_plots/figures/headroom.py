"""The share of the predicted heap that a trace's live data left unused.

A bar below zero is a trace that needed more than predicted.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd

from .. import style
from ..data import FINISHED, Dataset

NAME = "headroom"

PERCENT = 100

SERIAL = "SERIAL"


def unused_share(frame: pd.DataFrame) -> pd.Series:
    """Per trace, the median share of the predicted heap left unused, in percent.

    Only finished serial runs under the largest heap of their trace count.
    """
    runs = frame[(frame["exit_reason"] == FINISHED) & frame["uncapped"] & (frame["collector"] == SERIAL)]
    unused = (1 - runs["heap_after_gc_peak_mb"] / runs["predicted_heap_mb"]) * PERCENT

    return unused.groupby(runs["trace"]).median()


def render(data: Dataset, out: Path) -> Path | None:
    shares = unused_share(data.measurements)
    if shares.empty:
        return None

    traces = [trace for trace in style.trace_order(data.measurements) if trace in shares.index]
    shares = shares.loc[traces]
    colors = [style.SEVERITY(1.0) if share < 0 else style.SEVERITY(share / PERCENT) for share in shares]

    fig, ax = style.new_figure(style.COLUMN, 0.3 * len(traces) + 0.9)
    positions = range(len(traces))
    ax.barh(positions, shares, color=colors, height=0.6)

    ax.set_yticks(positions, traces)
    ax.set_ylim(len(traces) - 0.5, -0.5)
    style.linear_axis(ax, "x", "%")
    ax.set_xlabel("Predicted heap left unused")

    return style.save(fig, out, NAME)
