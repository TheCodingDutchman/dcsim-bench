from __future__ import annotations

import traceback
from collections.abc import Sequence
from pathlib import Path

from .. import experiments, style
from ..experiments import DISPATCHER, MODEL_EVALUATION, MODEL_SHAPE
from ..study import HeapStudy
from . import failure_models, hosts, memory_held, packing, real_traces, slowdown, terms, total_time

OF_EXPERIMENT = {
    MODEL_SHAPE.name: (failure_models, memory_held, slowdown, hosts, terms),
    MODEL_EVALUATION.name: (real_traces,),
    DISPATCHER.name: (packing, total_time),
}


def draw_named(study: HeapStudy, name: str, formats: Sequence[str] = style.DEFAULT_FORMATS) -> bool:
    store = study.store
    experiment, slash, only = name.partition("/")
    figures = chosen(experiments.named(experiment).name, only or None)

    print(f"{experiment}, into {store.figures(experiment)}")
    with_results = []

    for figure in figures:
        missing = [part for part in figure.PARTS if not store.has(part)]

        if missing:
            print(f"{figure.NAME}: skipped, no results of {', '.join(missing)}")
        else:
            with_results.append(figure)

    if only and not with_results:
        return False

    if terms in with_results:
        study.write_tables(store.tables(experiment))

    return draw(with_results, study, store.figures(experiment), formats)


def chosen(experiment: str, only: str | None) -> tuple:
    figures = OF_EXPERIMENT.get(experiment, ())
    if only is None:
        return figures

    named = tuple(figure for figure in figures if figure.NAME == only)
    if not named:
        raise ValueError(
            f"{experiment} has no figure '{only}'. Its figures are: {', '.join(figure.NAME for figure in figures)}."
        )

    return named


def draw(figures, study: HeapStudy, out: Path, formats: Sequence[str] = style.DEFAULT_FORMATS) -> bool:
    all_drawn = True

    for figure in figures:
        try:
            drawn = figure.render(study)
            if drawn is not None:
                style.save(drawn, out, figure.NAME, formats)
        except ValueError as refused:
            print(f"{figure.NAME}: not drawn. {refused}")
            all_drawn = False
            continue
        except Exception:
            traceback.print_exc()
            print(f"{figure.NAME}: failed")
            all_drawn = False
            continue

        print(f"{figure.NAME}: {out / figure.NAME} as {', '.join(formats)}" if drawn else f"{figure.NAME}: skipped, nothing to plot")

    return all_drawn
