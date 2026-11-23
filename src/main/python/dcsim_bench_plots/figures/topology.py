"""Wall time at each host count the same workload ran on, grouped by trace.

A topology moves the run time either way.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd

from .. import style
from ..data import FINISHED, KILLED, Dataset, axis

NAME = "topology"

BAR = "#0072B2"

BAR_HEIGHT = 0.17

# The room between the bars of two traces, in bars
GROUP_GAP = 0.6


def time_by_hosts(frame: pd.DataFrame) -> pd.DataFrame:
    """Per trace, the runs along the host axis that finished or were killed at the time limit, in host order."""
    points = axis(frame, "hosts")
    points = points[points["exit_reason"].isin([FINISHED, KILLED])]
    table = points.assign(finished=points["exit_reason"] == FINISHED)

    return table[["trace", "hosts", "wall_s", "finished"]].sort_values(["trace", "hosts"])


def render(data: Dataset, out: Path) -> Path | None:
    table = time_by_hosts(data.measurements)
    if table.empty:
        return None

    traces = [trace for trace in style.trace_order(data.measurements) if trace in set(table["trace"])]
    fig, ax = style.new_figure(style.COLUMN, 0.7 + BAR_HEIGHT * (len(table) + GROUP_GAP * len(traces)))

    # Bars run from the top down, one per host count, with a gap between the traces
    positions, labels = [], []
    cursor = 0.0
    for trace in traces:
        for run in table[table["trace"] == trace].itertuples():
            bar = {"color": BAR} if run.finished else style.CENSORED_BAR
            ax.barh(cursor, run.wall_s, height=0.8, **bar)
            positions.append(cursor)
            labels.append(f"{trace}, {style.hosts_label(run.hosts)}")
            cursor += 1

        cursor += GROUP_GAP

    ax.set_yticks(positions, labels)
    ax.set_ylim(cursor - GROUP_GAP - 0.4, -0.6)
    ax.tick_params(axis="y", length=0)

    style.linear_axis(ax, "x")
    ax.set_xlim(left=0)
    ax.set_xlabel("Wall time [s]")
    if not table["finished"].all():
        ax.legend(handles=[style.censored_handle()], loc="lower right")

    return style.save(fig, out, NAME)
