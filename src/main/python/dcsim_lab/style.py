from __future__ import annotations

import re
import shutil
from collections.abc import Sequence
from pathlib import Path

import matplotlib

matplotlib.use("Agg")

import matplotlib.pyplot as plt  # noqa: E402
from matplotlib.ticker import FuncFormatter, LogLocator, MaxNLocator, NullFormatter, NullLocator  # noqa: E402

COLUMN = 3.5
DOUBLE = 7.16

PALETTE = ("#0072B2", "#E69F00", "#009E73", "#D55E00", "#56B4E9", "#CC79A7")

INK = "#222222"
MUTED = "#8a8a8a"
GUIDE = "#dddddd"

BAND = "#ebebeb"

STANDARD_LOADER = "#D55E00"
EFFICIENT_LOADER = "#0072B2"

PAPER_NAMES = {
    "marconi": "Academic trace 1",
    "surf": "Academic trace 2",
    "borg_week": "Industry trace 1",
    "bitbrains-full": "Industry trace 2",
    "borg_day": "Industry trace 3",
    "bitbrains-small": "Industry trace 4",
    "solvinity": "Industry trace 5",
    "simple_workload": "Single-task trace",
}
EXAMPLE_TRACES = ("marconi", "borg_week", "surf", "bitbrains-full")

MAGNITUDES = ((1e9, "G"), (1e6, "M"), (1e3, "k"))

SPAN_THAT_NEEDS_A_LOG_AXIS = 100

MB_PER_GB = 1024

PGF = "pgf"
FORMATS = ("pdf", "png", PGF)
DEFAULT_FORMATS = ("pdf", "png")
LATEX = "pdflatex"

RC = {
    "font.family": "sans-serif",
    "font.size": 8,
    "axes.labelsize": 8,
    "xtick.labelsize": 7,
    "ytick.labelsize": 7,
    "legend.fontsize": 7,
    "legend.frameon": False,
    "legend.handlelength": 1.2,
    "axes.linewidth": 0.6,
    "xtick.major.width": 0.6,
    "ytick.major.width": 0.6,
    "axes.spines.top": False,
    "axes.spines.right": False,
    "lines.linewidth": 1.2,
    "lines.markersize": 4,
    "pdf.fonttype": 42,
    "ps.fonttype": 42,
    "pgf.texsystem": LATEX,
    "pgf.rcfonts": False,
    "savefig.dpi": 300,
}


def new_figure(width: float, height: float, ncols: int = 1, nrows: int = 1, **subplot_options):
    plt.rcParams.update(RC)
    return plt.subplots(nrows, ncols, figsize=(width, height), constrained_layout=True, **subplot_options)


def panel(ax, letter: str, caption: str = "") -> None:
    ax.text(
        0.02,
        0.97,
        letter,
        transform=ax.transAxes,
        fontsize=8,
        fontweight="bold",
        va="top",
        ha="left",
        bbox={"boxstyle": "square,pad=0.2", "facecolor": "white", "edgecolor": INK, "linewidth": 0.6},
    )

    if caption:
        ax.annotate(
            caption,
            (0.02, 0.97),
            xycoords="axes fraction",
            xytext=(14, 0),
            textcoords="offset points",
            fontsize=8,
            va="top",
        )


def beside(ax, end: float, y: float, text: str, color: str = INK, va: str = "center") -> None:
    ax.annotate(
        text,
        xy=(1, y),
        xycoords=("axes fraction", "data"),
        xytext=(end, 0),
        textcoords="offset points",
        ha="right",
        va=va,
        fontsize=7,
        color=color,
        annotation_clip=False,
    )


def paper_name(trace: str) -> str:
    return PAPER_NAMES.get(trace, trace)


def trace_kind(trace: str) -> str:
    return re.sub(r" \d+$", "", PAPER_NAMES[trace]) if trace in PAPER_NAMES else trace


def hosts_label(hosts: float) -> str:
    return "1 host" if hosts == 1 else f"{hosts:g} hosts"


def compact(value: float, suffix: str = "") -> str:
    for scale_, unit in MAGNITUDES:
        if value >= scale_:
            return f"{value / scale_:.3g}{unit}{suffix}"

    return f"{value:.3g}{suffix}"


def linear_axis(ax, which: str, suffix: str = "") -> None:
    axis = ax.xaxis if which == "x" else ax.yaxis
    axis.set_major_locator(MaxNLocator(nbins=5, steps=[1, 2, 2.5, 5, 10]))
    axis.set_major_formatter(FuncFormatter(lambda value, _: compact(value, suffix)))


def log_axis(ax, which: str, suffix: str = "") -> None:
    axis = ax.xaxis if which == "x" else ax.yaxis
    (ax.set_xscale if which == "x" else ax.set_yscale)("log")

    axis.set_major_locator(LogLocator(base=10, numticks=12))
    axis.set_minor_locator(LogLocator(base=10, subs=range(2, 10), numticks=12))
    axis.set_minor_formatter(NullFormatter())
    axis.set_major_formatter(FuncFormatter(lambda value, _: compact(value, suffix)))


def ratio_axis(ax, which: str, low: float, high: float) -> None:
    if high / low >= SPAN_THAT_NEEDS_A_LOG_AXIS:
        log_axis(ax, which, "×")
        return

    (ax.set_xscale if which == "x" else ax.set_yscale)("log", base=2)
    axis = ax.xaxis if which == "x" else ax.yaxis

    axis.set_major_locator(LogLocator(base=2, subs=(1.0,), numticks=12))
    axis.set_minor_locator(NullLocator())
    axis.set_major_formatter(FuncFormatter(lambda ratio, _: f"{ratio:g}×"))


def gib(heap_mb: float) -> str:
    return f"{heap_mb / MB_PER_GB:.3g} GiB"


def whole_numbers(ax, which: str = "y") -> None:
    axis = ax.yaxis if which == "y" else ax.xaxis
    axis.set_major_formatter(FuncFormatter(lambda value, _: f"{value:,.0f}"))


def save(fig, out: Path, name: str, formats: Sequence[str] = DEFAULT_FORMATS) -> None:
    out.mkdir(parents=True, exist_ok=True)

    for format in formats:
        fig.savefig(out / f"{name}.{format}", bbox_inches="tight", pad_inches=0.02)

    plt.close(fig)


def require_latex(formats: Sequence[str]) -> None:
    if PGF in formats and shutil.which(LATEX) is None:
        raise ValueError(
            f"A PGF figure needs {LATEX}: Matplotlib measures the text of the figure with it. "
            "Install TeX Live with the packages pgf and underscore, or leave out --format pgf."
        )
