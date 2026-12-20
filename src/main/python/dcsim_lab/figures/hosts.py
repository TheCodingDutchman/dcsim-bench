from __future__ import annotations

import numpy as np
import pandas as pd
from matplotlib.figure import Figure
from matplotlib.lines import Line2D

from .. import style
from ..heap_model import THOUSAND
from ..study import SHAPED_FROM, HeapStudy

NAME = "hosts"
PARTS = SHAPED_FROM

WORKLOAD = "hosts-"
HOSTS_WEIGHT = "hosts"

MEASURED = {"linestyle": "", "marker": "o", "markersize": 4.5, "color": style.INK}
FORMULA = {"color": style.EFFICIENT_LOADER, "linewidth": 1.2}
WITHOUT_HOSTS = {"color": style.MUTED, "linewidth": 1.0, "linestyle": "--"}


def needs_by_hosts(needs: pd.DataFrame) -> pd.DataFrame:
    searched = needs[needs["trace"].str.startswith(WORKLOAD) & needs["efficient"] & ~needs["censored"]]
    return searched.sort_values("hosts").reset_index(drop=True)


def predictions(study: HeapStudy, trace: pd.DataFrame, hosts: np.ndarray) -> pd.DataFrame:
    on_these_hosts = pd.concat([trace.iloc[[0]]] * len(hosts), ignore_index=True).assign(H=hosts / THOUSAND)

    a_host_for_free = study.weights.copy()
    a_host_for_free[study.model.names().index(HOSTS_WEIGHT)] = 0.0

    return pd.DataFrame(
        {
            "hosts": hosts,
            "formula": study.model.predict(on_these_hosts, study.weights),
            "without_hosts": study.model.predict(on_these_hosts, a_host_for_free),
        }
    )


def render(study: HeapStudy) -> Figure | None:
    searched = needs_by_hosts(study.needs)
    if searched.empty:
        return None

    hosts = np.geomspace(searched["hosts"].min(), searched["hosts"].max(), 80)
    predicted = predictions(study, searched, hosts)
    fig, ax = style.new_figure(style.COLUMN, 2.3)

    ax.plot(predicted["hosts"], predicted["without_hosts"], zorder=1, **WITHOUT_HOSTS)
    ax.plot(predicted["hosts"], predicted["formula"], zorder=2, **FORMULA)
    ax.plot(searched["hosts"], searched["need_mb"], zorder=3, **MEASURED)

    style.log_axis(ax, "x")
    ax.set_xlabel("Hosts")
    ax.set_ylim(0, max(searched["need_mb"].max(), predicted["formula"].max()) * 1.15)
    ax.set_ylabel("Minimum required memory [MiB]")

    handles = [
        Line2D([], [], label="Measured", **MEASURED),
        Line2D([], [], label="Formula", **FORMULA),
        Line2D([], [], label="Without hosts term", **WITHOUT_HOSTS),
    ]
    ax.legend(handles=handles, loc="upper left")

    return fig
