"""What each failure model does to the wall time of each trace and number of hosts.

A cell holds the wall time under one failure model, divided by the wall time of the same settings under the failure
model of the reference point, which is no failures in most grids. Blue is a run that failures made faster, and
vermilion one that they made slower. The failure models run from the rarest failures to the most frequent, so that
a row reads as what more failures do to its workload. Each setting of the output tables has a panel of its own.
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
import pandas as pd
from matplotlib.colors import LinearSegmentedColormap, LogNorm

from .. import style
from ..data import FINISHED, SETTINGS, Dataset, reference_points
from ..prefabs import HOURS_BETWEEN_FAILURES, from_rarest

NAME = "failures"

# What two runs share when only their failure model tells them apart; the heap is left to the median
COMPARED = ["trace", *[setting for setting in SETTINGS if setting not in ("failure_model", "heap_mb")]]

CELL = ["trace", "hosts", "tables", "failure_model"]

# Two opposite hues around a neutral middle: faster than the reference, the same, slower
CHANGE = LinearSegmentedColormap.from_list("change", ["#0072B2", "#f1f1f1", "#D55E00"])
SCALE = LogNorm(vmin=0.25, vmax=4, clip=True)

# A cell names its ratio once it is this far from one, and in white once it is far enough for a dark fill
NAMED = 1.2
DARK = 2.5

# A panel with more failure models than this has cells too narrow for a number
WIDEST_NUMBERED = 12

PANEL_NAMES = {"NONE": "No output tables", "HOST_ONLY": "Host table only", "ALL": "All output tables"}

ROW_HEIGHT = 0.17
LABELS_HEIGHT = 1.9


def wall_by_failure(frame: pd.DataFrame) -> pd.DataFrame:
    """Per trace, hosts, tables and failure model: the wall time over that of the reference failure model.

    The wall time of a setting is the median of its finished runs, over its heaps and its repeats. Two settings are
    compared when the failure model alone tells them apart. A cell is the median of these ratios over the settings
    that it gathers, and the reference failure model itself has no cell.
    """
    finished = frame[frame["exit_reason"] == FINISHED]
    walls = finished.groupby([*COMPARED, "failure_model"], as_index=False)["wall_s"].median()

    reference = reference_points(frame).set_index("trace")["failure_model"]
    walls = walls.assign(reference_model=walls["trace"].map(reference)).dropna(subset=["reference_model"])

    baseline = walls[walls["failure_model"] == walls["reference_model"]]
    compared = walls.merge(baseline[[*COMPARED, "wall_s"]], on=COMPARED, suffixes=("", "_reference"))
    compared = compared[compared["failure_model"] != compared["reference_model"]]
    compared = compared.assign(ratio=compared["wall_s"] / compared["wall_s_reference"])

    return compared.groupby(CELL, as_index=False)["ratio"].median()


def model_labels(models: list[str]) -> list[str]:
    """A prefab is named with the hours between two of its failures; any other failure model has its name alone."""
    return [
        f"{model}, {HOURS_BETWEEN_FAILURES[model]:,.0f} h" if model in HOURS_BETWEEN_FAILURES else model
        for model in models
    ]


def render(data: Dataset, out: Path) -> Path | None:
    table = wall_by_failure(data.measurements)
    if table.empty:
        return None

    rows = style.pairs_in_order(table, data.measurements)
    models = from_rarest(sorted(table["failure_model"].unique()))
    panels = [tables for tables in PANEL_NAMES if tables in set(table["tables"])]
    fig, axes = style.new_figure(
        style.DOUBLE,
        LABELS_HEIGHT + ROW_HEIGHT * len(rows),
        ncols=len(panels),
        sharey=True,
        squeeze=False,
    )

    for ax, tables, letter in zip(axes[0], panels, "ABC"):
        ratios = matrix(table[table["tables"] == tables], rows, models)
        image = ax.imshow(np.ma.masked_invalid(ratios), cmap=CHANGE, norm=SCALE, aspect="auto")

        # A cell without a finished run on both sides stays empty, with a dash to tell it from a ratio of one
        for y, x in np.argwhere(np.isnan(ratios)):
            ax.text(x, y, "–", ha="center", va="center", fontsize=6, color=style.MUTED)

        if len(models) <= WIDEST_NUMBERED:
            name_cells(ax, ratios)

        # White gaps between the cells
        ax.set_xticks(np.arange(-0.5, len(models)), minor=True)
        ax.set_yticks(np.arange(-0.5, len(rows)), minor=True)
        ax.grid(which="minor", color="white", linewidth=1.2)
        ax.tick_params(which="both", length=0)
        for spine in ax.spines.values():
            spine.set_visible(False)

        ax.set_xticks(range(len(models)), model_labels(models), rotation=90)
        ax.xaxis.tick_top()
        ax.set_title(f"{letter}   {PANEL_NAMES[tables]}", fontsize=8, fontweight="bold", loc="left")

    axes[0][0].set_yticks(range(len(rows)), rows["label"])
    axes[0][0].set_ylim(len(rows) - 0.5, -0.5)

    reference = reference_points(data.measurements)["failure_model"].mode()[0]
    bar = fig.colorbar(image, ax=axes, orientation="horizontal", location="bottom", shrink=0.4, aspect=30)
    bar.set_ticks([0.25, 0.5, 1, 2, 4], labels=["≤¼×", "½×", "1×", "2×", "≥4×"])
    bar.minorticks_off()
    bar.set_label(f"Wall time ÷ wall time of the same settings under the failure model {reference}")
    bar.outline.set_visible(False)

    return style.save(fig, out, NAME)


def matrix(cells: pd.DataFrame, rows: pd.DataFrame, models: list[str]) -> np.ndarray:
    """The ratios of one panel: a row per trace and hosts, a column per failure model, and no number without a run."""
    ratios = cells.pivot_table(index=["trace", "hosts"], columns="failure_model", values="ratio")
    ratios = ratios.reindex(index=pd.MultiIndex.from_frame(rows[["trace", "hosts"]]), columns=models)

    return ratios.to_numpy(dtype=float)


def name_cells(ax, ratios: np.ndarray) -> None:
    for (y, x), ratio in np.ndenumerate(ratios):
        if np.isnan(ratio) or 1 / NAMED < ratio < NAMED:
            continue

        far = ratio >= DARK or ratio <= 1 / DARK
        ax.text(x, y, f"{ratio:.2g}", ha="center", va="center", fontsize=6, color="white" if far else style.INK)
