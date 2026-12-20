from __future__ import annotations

import string

import numpy as np
import pandas as pd
from matplotlib.figure import Figure
from matplotlib.lines import Line2D
from matplotlib.patches import Patch

from .. import style
from ..heap_model import CHOSEN, VARIANTS, WITHIN, spread
from ..study import SHAPED_FROM, UNSEEN, HeapStudy, Shaped

NAME = "terms"
PARTS = SHAPED_FROM

NOT_DRAWN = ("+ buffer slots", "the same as two phases, added up")
STEPS = [name for name in VARIANTS if name not in NOT_DRAWN]

HEIGHT_OF_A_ROW = 0.46
JITTER = 0.26

LETTERS_LEFT_OF_THE_AXIS = -0.055
CIRCLE = {"marker": "o", "markersize": 10, "color": "black", "markeredgewidth": 0}
LETTER = {"ha": "center", "va": "center", "fontsize": 6.5, "fontweight": "bold", "color": "white"}

END_OF_THE_ACCURACY = 30
ROOM_BESIDE_THE_MARKS = 1.25
HINT = {"xycoords": ("data", "axes fraction"), "textcoords": "offset points", "va": "bottom", "fontsize": 7, "color": style.MUTED}


def unseen_ratios(shaped: Shaped) -> pd.DataFrame:
    predictions = shaped.predictions
    return pd.DataFrame({name: predictions[f"{name}, {UNSEEN}"] / predictions["need_mb"] for name in STEPS})


def accuracy(ratios: pd.DataFrame) -> pd.Series:
    return ratios.apply(lambda of_a_step: spread(of_a_step)["within 10%"])


def letters(steps: list[str]) -> dict[str, str]:
    return dict(zip(string.ascii_uppercase, steps))


def render(study: HeapStudy) -> Figure | None:
    ratios = unseen_ratios(study.shaped)
    accurate = accuracy(ratios)
    fig, ax = style.new_figure(style.COLUMN, 0.95 + HEIGHT_OF_A_ROW * len(ratios.columns))
    generator = np.random.default_rng(0)
    beside_the_axis = ax.get_yaxis_transform()

    ax.axvspan(1 / WITHIN, WITHIN, color=style.BAND, linewidth=0, zorder=0)
    ax.axvline(1, color=style.MUTED, linewidth=0.8, zorder=1)

    for y, (letter, name) in enumerate(letters(list(ratios.columns)).items()):
        values = ratios[name].to_numpy()
        color = style.EFFICIENT_LOADER if name == CHOSEN else style.MUTED
        scattered = y + generator.uniform(-JITTER, JITTER, len(values))

        ax.plot(values, scattered, linestyle="", marker="o", markersize=2.2, color=color, alpha=0.7, zorder=3)
        ax.plot([LETTERS_LEFT_OF_THE_AXIS], [y], linestyle="", transform=beside_the_axis, clip_on=False, **CIRCLE)
        ax.text(LETTERS_LEFT_OF_THE_AXIS, y, letter, transform=beside_the_axis, **LETTER)
        style.beside(ax, END_OF_THE_ACCURACY, y, f"{accurate[name]:.0%}")

    low, high = ratios.min().min() / ROOM_BESIDE_THE_MARKS, ratios.max().max() * ROOM_BESIDE_THE_MARKS
    ax.set_yticks([])
    ax.set_ylim(len(ratios.columns) - 0.5, -0.5)
    style.ratio_axis(ax, "x", low, high)
    ax.set_xlim(low, high)
    ax.set_xlabel("Predicted ÷ required memory")

    ax.annotate(r"$\leftarrow$ too little", (1, 1), xytext=(-4, 2), ha="right", **HINT)
    ax.annotate(r"too much $\rightarrow$", (1, 1), xytext=(4, 2), ha="left", **HINT)
    style.beside(ax, END_OF_THE_ACCURACY, -0.6, "Accuracy", color=style.MUTED, va="bottom")

    handles = [
        Line2D([], [], linestyle="", marker="o", markersize=4, color=style.EFFICIENT_LOADER, label="Final model"),
        Line2D([], [], linestyle="", marker="o", markersize=4, color=style.MUTED, label="Earlier step"),
        Patch(color=style.BAND, label="Accurate: within 10%"),
    ]
    fig.legend(handles=handles, loc="outside lower center", ncol=2)

    return fig
