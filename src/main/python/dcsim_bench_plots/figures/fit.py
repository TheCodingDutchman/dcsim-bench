"""Measured against predicted, for peak heap and for wall time: how the shipped model fits.

Every run of a whole trace is one mark.
"""

from __future__ import annotations

from pathlib import Path

import pandas as pd
from matplotlib.lines import Line2D
from matplotlib.patches import Patch

from .. import style
from ..data import FINISHED, KILLED, Dataset

NAME = "fit"

FACTOR = 2

BAND = "#ebebeb"

WHOLE_TRACE = 1.0

PANELS = (("predicted_heap", "measured_heap", "heap [MB]"), ("predicted_seconds", "measured_seconds", "time [s]"))


def predicted_and_measured(frame: pd.DataFrame) -> pd.DataFrame:
    """Each run of a whole trace that finished or was killed at the limit: its predicted and measured seconds.

    The heap columns are filled only where the run finished under the largest heap of its trace.
    """
    runs = frame[frame["exit_reason"].isin([FINISHED, KILLED]) & (frame["sample_fraction"] == WHOLE_TRACE)]
    finished = runs["exit_reason"] == FINISHED
    heap_measured = finished & runs["uncapped"]

    return pd.DataFrame(
        {
            "trace": runs["trace"].to_numpy(),
            "point": runs["point"].to_numpy(),
            "finished": finished.to_numpy(),
            "predicted_heap": runs["predicted_heap_mb"].where(heap_measured).to_numpy(),
            "measured_heap": runs["heap_after_gc_peak_mb"].where(heap_measured).to_numpy(),
            "predicted_seconds": runs["predicted_seconds"].to_numpy(),
            "measured_seconds": runs["wall_s"].to_numpy(),
        }
    )


def render(data: Dataset, out: Path) -> Path | None:
    table = predicted_and_measured(data.measurements)
    panels = [table.dropna(subset=[predicted, measured]) for predicted, measured, _ in PANELS]
    if any(rows.empty for rows in panels):
        return None

    traces = style.trace_order(data.measurements)
    colors = style.trace_colors(traces)
    fig, axes = style.new_figure(style.COLUMN, 2.1, ncols=2)

    for ax, rows, (predicted, measured, quantity) in zip(axes, panels, PANELS):
        low = min(rows[predicted].min(), rows[measured].min()) / FACTOR
        high = max(rows[predicted].max(), rows[measured].max()) * FACTOR

        # The band of predictions within a factor of the measurement, and the diagonal of exact ones
        ax.fill_between(
            [low, high],
            [low / FACTOR, high / FACTOR],
            [low * FACTOR, high * FACTOR],
            color=BAND,
            linewidth=0,
            zorder=0,
        )
        ax.plot([low, high], [low, high], color=style.MUTED, linewidth=0.8, zorder=1)

        for trace in traces:
            runs = rows[rows["trace"] == trace]
            done, killed = runs[runs["finished"]], runs[~runs["finished"]]
            ax.scatter(done[predicted], done[measured], s=14, color=colors[trace], zorder=2)
            ax.scatter(
                killed[predicted],
                killed[measured],
                s=22,
                marker="^",
                facecolors="none",
                edgecolors=colors[trace],
                zorder=2,
            )

        style.log_axis(ax, "x")
        style.log_axis(ax, "y")
        ax.set_xlim(low, high)
        ax.set_ylim(low, high)
        ax.set_aspect("equal")
        ax.set_xlabel(f"Predicted {quantity}")
        ax.set_ylabel(f"Measured {quantity}")

    handles = [Line2D([], [], color=colors[trace], marker="o", linestyle="", label=trace) for trace in traces]
    handles.append(Patch(color=BAND, label=f"within {FACTOR}x"))
    if not table["finished"].all():
        hollow_triangle = {"marker": "^", "markerfacecolor": "none", "markeredgecolor": style.INK}
        handles.append(Line2D([], [], linestyle="", label=style.KILLED_LABEL, **hollow_triangle))
    fig.legend(handles=handles, loc="outside lower center", ncol=3)

    return style.save(fig, out, NAME)
