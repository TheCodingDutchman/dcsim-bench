from __future__ import annotations

import numpy as np
import pandas as pd
from matplotlib.figure import Figure
from matplotlib.lines import Line2D
from matplotlib.ticker import FuncFormatter, MultipleLocator

from .. import style
from ..study import CURRENT, FITTED, SHAPED_FROM, TESTED_ON, HeapStudy

NAME = "real-traces"
PARTS = (*SHAPED_FROM, *TESTED_ON)

ROWS = {CURRENT: ("Old model", style.STANDARD_LOADER), FITTED: ("Proposed model", style.EFFICIENT_LOADER)}

MARKERS = ("o", "s", "^", "v", "D", "P", "X", "*")
SIZE_BESIDE_A_CIRCLE = {"o": 1.0, "s": 0.86, "^": 1.08, "v": 1.08, "D": 0.78, "P": 1.12, "X": 1.12, "*": 1.45}
MARK_SIZE = 4.6
SPACE_OF_A_MARK = 5.2

POINTS_PER_INCH = 72
HEIGHT_OF_A_ROW = 1.25
AXES_SHARE_OF_THE_WIDTH = 0.72
LARGEST_RATIO_SHOWN = 6


def predicted_over_needed(test: pd.DataFrame) -> pd.DataFrame:
    ratios = test[["trace", "family", "hosts"]].copy()

    for model in ROWS:
        ratios[model] = test[model] / test["need_mb"]

    return ratios


def marks(families: list[str]) -> dict[str, str]:
    in_the_paper = [family for family in style.PAPER_NAMES if family in families]
    others = [family for family in families if family not in style.PAPER_NAMES]

    return {family: MARKERS[index % len(MARKERS)] for index, family in enumerate([*in_the_paper, *others])}


def swarm(positions: np.ndarray, diameter: float) -> np.ndarray:
    offsets = np.zeros(len(positions))
    placed: list[tuple[float, float]] = []

    steps = np.arange(0, 4 * len(positions)) * diameter * 0.25
    candidates = sorted([*steps, *-steps[1:]], key=abs)

    for index in np.argsort(positions):
        position = positions[index]
        offset = next(
            candidate for candidate in candidates if all(np.hypot(position - x, candidate - y) >= diameter for x, y in placed)
        )

        placed.append((position, offset))
        offsets[index] = offset

    return offsets


def render(study: HeapStudy) -> Figure | None:
    ratios = predicted_over_needed(study.test)
    shapes = marks(list(dict.fromkeys(ratios["family"])))

    width = style.DOUBLE * 0.8
    largest = max(LARGEST_RATIO_SHOWN, int(np.ceil(ratios[list(ROWS)].max().max())))
    fig, ax = style.new_figure(width, HEIGHT_OF_A_ROW * len(ROWS) + 0.9)

    ax.axvline(1, color=style.MUTED, linewidth=0.9, zorder=1)
    ax.grid(axis="x", color=style.GUIDE, linewidth=0.5, zorder=0)

    points_per_ratio = AXES_SHARE_OF_THE_WIDTH * width * POINTS_PER_INCH / largest
    rows_per_point = 1 / (HEIGHT_OF_A_ROW * POINTS_PER_INCH)

    for row, (model, (label, color)) in enumerate(ROWS.items()):
        heights = row + swarm(ratios[model].to_numpy() * points_per_ratio, SPACE_OF_A_MARK) * rows_per_point

        for family, shape in shapes.items():
            of_the_family = (ratios["family"] == family).to_numpy()
            ax.plot(
                ratios.loc[of_the_family, model],
                heights[of_the_family],
                linestyle="",
                marker=shape,
                markersize=MARK_SIZE * SIZE_BESIDE_A_CIRCLE[shape],
                color=color,
                markeredgewidth=0,
                zorder=3,
            )

    ax.axhline(0.5, color=style.GUIDE, linewidth=0.5, zorder=0)
    ax.set_xlim(0, largest)
    ax.xaxis.set_major_locator(MultipleLocator(1))
    ax.xaxis.set_major_formatter(FuncFormatter(lambda ratio, _: f"{ratio:g}×"))
    ax.set_xlabel("Predicted ÷ needed heap")

    ax.set_ylim(len(ROWS) - 0.5, -0.5)
    ax.set_yticks(range(len(ROWS)), [label for label, color in ROWS.values()])
    ax.tick_params(axis="y", length=0)
    ax.spines["left"].set_visible(False)

    handles = [
        Line2D(
            [],
            [],
            linestyle="",
            marker=shape,
            markersize=MARK_SIZE * SIZE_BESIDE_A_CIRCLE[shape],
            color=style.MUTED,
            markeredgewidth=0,
            label=style.paper_name(family),
        )
        for family, shape in shapes.items()
    ]
    handles.append(Line2D([], [], color=style.MUTED, linewidth=0.9, label="exact prediction"))
    fig.legend(handles=handles, loc="outside lower center", ncol=3)

    return fig
