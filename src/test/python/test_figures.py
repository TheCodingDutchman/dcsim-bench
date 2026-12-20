import shutil
from dataclasses import replace

import numpy as np
import pandas as pd
import pytest
from factory import SEARCH_RISE, alone_frame, row, search_frame, write_csv, write_dispatch
from made_up import CURRENT_MODEL_OVER_NEED, FAILURE_MODELS, HELD_OVER_NEED, NEED_UNDER_FAILURES_OVER_NEED

from dcsim_lab import cli, experiments, style
from dcsim_lab.figures import (
    catalogue,
    failure_models,
    hosts,
    memory_held,
    packing,
    real_traces,
    slowdown,
    terms,
    total_time,
)
from dcsim_lab.heap_model import CHOSEN, VARIANTS
from dcsim_lab.results import Store
from dcsim_lab.study import HeapStudy

EVERY_FIGURE = [figure for figures in catalogue.OF_EXPERIMENT.values() for figure in figures]


@pytest.mark.parametrize("figure", EVERY_FIGURE, ids=lambda figure: figure.NAME)
def test_every_figure_is_drawn_as_a_pdf_and_a_png(figure, study, tmp_path):
    assert catalogue.draw([figure], study, tmp_path)

    assert (tmp_path / f"{figure.NAME}.pdf").stat().st_size > 0 and (tmp_path / f"{figure.NAME}.png").stat().st_size > 0


@pytest.mark.parametrize("figure", EVERY_FIGURE, ids=lambda figure: figure.NAME)
def test_every_figure_reads_parts_that_exist(figure):
    assert [part.name for name in figure.PARTS for part in experiments.parts_named(name)] == list(figure.PARTS)


def test_every_experiment_has_its_figures():
    assert list(catalogue.OF_EXPERIMENT) == [experiment.name for experiment in experiments.ALL]
    of_the_shape = [figure.NAME for figure in catalogue.OF_EXPERIMENT["model-shape"]]
    assert of_the_shape == ["failure-models", "memory-held", "slowdown", "hosts", "terms"]
    assert [figure.NAME for figure in catalogue.OF_EXPERIMENT["model-evaluation"]] == ["real-traces"]
    assert [figure.NAME for figure in catalogue.OF_EXPERIMENT["dispatcher"]] == ["packing", "total-time"]


def test_the_needs_under_failures_are_those_of_the_example_traces_from_the_rarest_failures_on(study):
    needs = failure_models.needs_gib(study.store.measurements("min-memory"))

    assert set(needs.index) == set(style.EXAMPLE_TRACES) and needs["nofail"].is_monotonic_increasing
    assert list(needs.columns) == ["nofail", *FAILURE_MODELS]
    assert (needs[FAILURE_MODELS[-1]] / needs["nofail"]).round(2).eq(NEED_UNDER_FAILURES_OVER_NEED).all()
    assert needs[FAILURE_MODELS[0]].equals(needs["nofail"])


def test_the_needs_under_failures_leave_out_a_failure_model_that_one_trace_was_not_searched_under(study):
    searched = study.store.measurements("min-memory")
    one_search_less = searched[~((searched["trace"] == "surf") & (searched["failure_model"] == FAILURE_MODELS[0]))]

    assert list(failure_models.needs_gib(one_search_less).columns) == ["nofail", *FAILURE_MODELS[1:]]


def test_a_need_that_no_failure_model_moves_is_one_number_and_any_other_is_a_range():
    assert failure_models.range_label(pd.Series([2.2, 2.2, 2.2])) == "2.2"
    assert failure_models.range_label(pd.Series([2.21, 2.62, 2.4])) == "2.2–2.6"


def test_the_failure_models_are_ticked_where_the_hours_between_failures_pass_a_round_number():
    ticks = failure_models.ticks_at_round_hours(["Lanl05Exp", "Ldns04Exp", "G5k06Exp", "Overnet03Exp"], np.arange(4.0))

    assert ticks == {0.5: "1,000", 1.5: "100", 2.5: "10"}


def test_memory_is_held_under_the_smallest_and_the_largest_heap_that_every_example_trace_finished_under(study):
    needed = memory_held.needed_gib(study.store.measurements("min-memory"))
    held = memory_held.held_gib(study.store.measurements("heap-sweep"))

    needs, smaller, larger = memory_held.bars(needed, held)

    assert [group.label for group in (needs, smaller, larger)] == ["Needed", "Held, heap of 8 GiB", "Held, heap of 46.9 GiB"]
    assert set(needs.memory.index) == set(style.EXAMPLE_TRACES)
    assert (smaller.memory["median"] / needs.memory["min"]).round(2).eq(HELD_OVER_NEED).all()
    assert (larger.memory["median"] / smaller.memory["median"]).round(2).eq(round(48000 / 8192, 2)).all()
    assert (needs.memory["max"] / needs.memory["min"]).round(2).eq(NEED_UNDER_FAILURES_OVER_NEED).all()


def test_slowdown_measures_each_run_against_the_run_at_the_prediction():
    table = slowdown.costs(search_frame(("surf",)))

    by_heap = table.set_index("heap_mb")
    assert by_heap.loc[280, "wall_ratio"] == 1.0
    assert by_heap.loc[164, "wall_ratio"] == pytest.approx(6.0 / 5.0)
    assert by_heap.loc[140, "exit_reason"] == "OOM" and by_heap.loc[140, "heap_vs_smallest"] < 1
    assert by_heap.loc[min(SEARCH_RISE), "heap_vs_smallest"] == 1.0, "the smallest heap that finished"


def test_slowdown_takes_the_median_over_the_searches_at_each_step_of_the_heap():
    steps = slowdown.typical_costs(slowdown.costs(search_frame(("surf",))))

    first = steps.iloc[0]
    assert first["step"] == 1.0 and first["searches"] == 1
    assert first["median"] == pytest.approx(6.0 / 5.0)
    largest_step = slowdown.LARGEST_HEAP_OVER_MINIMUM + slowdown.HEAP_STEP_OVER_MINIMUM
    assert steps["step"].max() <= largest_step, "beyond it a search has only its roomiest run"


def test_slowdown_names_every_number_of_hosts_of_a_trace_that_a_heap_at_the_need_slows_by_half_or_more():
    steps = pd.DataFrame(
        {
            "trace": ["borg_week", "borg_week", "borg_week", "surf", "surf"],
            "hosts": [500, 500, 1534, 277, 277],
            "step": [1.0, 1.05, 1.0, 1.0, 1.05],
            "median": [1.5, 1.2, 1.2, 1.4, 1.0],
        }
    )

    assert slowdown.named_pairs(steps) == [("borg_week", 500), ("borg_week", 1534)]


def test_slowdown_names_a_trace_by_how_its_hosts_provision_it_and_by_their_number_where_that_is_not_known():
    assert slowdown.label("borg_week", 500) == "Industry trace, under-provisioned"
    assert slowdown.label("borg_week", 1534) == "Industry trace, well-provisioned"
    assert slowdown.label("surf", 277) == "Academic trace, 277 hosts"


def test_the_legend_of_slowdown_has_three_words_at_most_in_each_entry(study):
    legend = slowdown.render(study).axes[0].get_legend()

    assert all(len(text.get_text().split()) <= 3 for text in legend.get_texts())
    assert slowdown.BAND_LABEL == "10th–90th percentile"


def test_the_need_of_a_trace_of_few_tasks_is_given_on_each_number_of_hosts_under_the_efficient_loader(study):
    searched = hosts.needs_by_hosts(study.needs)

    assert list(searched["hosts"]) == [7, 625, 6250, 25000] and searched["efficient"].all()
    assert set(searched["tasks"]) == {100} and searched["need_mb"].is_monotonic_increasing


def test_without_its_hosts_term_the_formula_predicts_the_same_memory_on_any_number_of_hosts(study):
    searched = hosts.needs_by_hosts(study.needs)

    predicted = hosts.predictions(study, searched, searched["hosts"].to_numpy(dtype=float))

    assert (predicted["formula"] / searched["need_mb"]).between(0.9, 1.1).all()
    assert predicted["without_hosts"].nunique() == 1
    assert predicted["without_hosts"].iloc[-1] < 0.5 * searched["need_mb"].iloc[-1], "far too little on 25,000 hosts"
    assert predicted["without_hosts"].iloc[0] == pytest.approx(predicted["formula"].iloc[0], rel=0.01), "and right on seven"


def test_the_terms_are_judged_on_unseen_families(study):
    ratios = terms.unseen_ratios(study.shaped)

    assert list(ratios.columns) == terms.STEPS and len(ratios) == len(study.rows)
    assert set(terms.NOT_DRAWN) < set(VARIANTS), "the tables keep what the figure leaves out"
    assert not set(terms.NOT_DRAWN) & set(terms.STEPS)
    assert ratios[CHOSEN].between(0.9, 1.1).all()


def test_the_accuracy_of_a_step_is_the_share_of_its_unseen_predictions_within_ten_percent():
    ratios = pd.DataFrame({"first": [0.5, 0.95, 1.05, 1.2], "final": [0.92, 1.0, 1.0, 1.09]})

    assert terms.accuracy(ratios).to_dict() == {"first": 0.5, "final": 1.0}


def test_the_terms_are_drawn_with_a_plain_axis_and_a_short_legend(study):
    figure = terms.render(study)

    written = [text.get_text() for text in figure.axes[0].texts]
    assert figure.axes[0].get_xlabel() == "Predicted ÷ required memory"
    assert set("ABCDE") <= set(written) and "F" not in written, "a row has a letter, and the caption names its step"
    assert not set(VARIANTS) & set(written)

    letters = [text for text in figure.axes[0].texts if text.get_text() in set("ABCDE")]
    circles = [line for line in figure.axes[0].lines if line.get_markersize() == terms.CIRCLE["markersize"]]
    assert {text.get_color() for text in letters} == {"white"} and {line.get_markerfacecolor() for line in circles} == {"black"}
    assert len(circles) == len(letters) == 5
    assert [text.get_text() for text in figure.legends[0].get_texts()] == ["Final model", "Earlier step", "Accurate: within 10%"]


def test_the_steps_are_lettered_from_the_first_to_the_final_model():
    lettered = terms.letters(terms.STEPS)

    assert list(lettered) == list("ABCDE")
    assert lettered["A"] == "a cost per fragment and per task" and lettered["B"] == "+ tasks alive and running"
    assert lettered["C"] == "+ hosts" and lettered["D"] == "the larger of the two phases"
    assert lettered["E"] == "JVM arrays optimizations considered"


def test_the_terms_fit_one_column_and_are_about_square(study):
    width, height = terms.render(study).get_size_inches()

    assert width == style.COLUMN and 0.9 <= height / width <= 1.1


def test_the_terms_come_with_the_numbers_of_the_fit(study):
    assert cli.main(["figures", "model-shape/terms", "--results", str(study.store.root)]) == 0

    tables = study.store.tables("model-shape")
    assert {file.name for file in tables.glob("*.csv")} == {"weights.csv", "variants.csv", "task-costs.csv", "needs.csv"}
    assert "per_task_counts" not in (tables / "needs.csv").read_text().splitlines()[0].split(",")


def test_both_models_are_divided_by_the_need_of_each_real_trace_and_hosts(study):
    ratios = real_traces.predicted_over_needed(study.test)

    assert len(ratios) == 18
    assert ratios["current model"].round(6).eq(CURRENT_MODEL_OVER_NEED).all()
    assert ratios["fitted model"].between(0.9, 1.1).all()


def test_the_real_traces_are_drawn_with_a_row_for_the_old_model_and_one_for_the_proposed_model(study):
    rows = real_traces.render(study).axes[0].get_yticklabels()

    assert [row.get_text() for row in rows] == ["Old model", "Proposed model"]


def test_a_trace_and_its_efficient_twin_share_a_mark_and_the_traces_of_the_paper_come_first():
    marks = real_traces.marks(["made-up", "surf", "marconi"])

    assert list(marks) == ["marconi", "surf", "made-up"] and len(set(marks.values())) == 3


def test_a_swarm_keeps_marks_of_the_same_value_apart():
    offsets = real_traces.swarm(np.array([10.0, 10.0, 10.0, 40.0]), diameter=5.0)

    assert offsets[3] == 0.0 and sorted(offsets[:3]) == [-5.0, 0.0, 5.0]


def dispatched(tmp_path, administrator: bool = True) -> HeapStudy:
    store = Store(tmp_path)
    write_dispatch(store.directory("web-dispatch-large"), administrator)

    store.directory("syn-test-failures").mkdir()
    write_csv(alone_frame(), store.directory("syn-test-failures") / "measurements.csv")

    return HeapStudy(store, traces=tmp_path)


def test_the_nodes_in_use_are_the_cpus_allocated_in_the_partition_over_those_of_a_node(tmp_path):
    busy = packing.nodes_in_use(dispatched(tmp_path).store.dispatched("web-dispatch-large"))

    assert list(busy["minute"]) == [0.0, 0.5, 3.0] and list(busy["nodes"]) == [0.0, 1.0, 0.0]


def test_a_node_takes_the_runs_that_its_memory_and_its_cores_hold():
    node = packing.Slot(cores=16, memory_mb=56000.0)

    assert node.runs_without_a_table_that_fit(2192.46) == 16, "the cores are the limit"
    assert node.runs_without_a_table_that_fit(2640.72) == 15, "the memory is the limit"
    assert node.runs_without_a_table_that_fit(3918.58) == 11 and node.runs_without_a_table_that_fit(7629.57) == 6


def test_the_runs_on_a_node_are_measured_for_the_fitted_model_and_computed_for_the_current_one(tmp_path):
    sent = dispatched(tmp_path).store.dispatched("web-dispatch-large")

    packed = packing.runs_on_a_node(sent, alone_frame()).set_index("trace")

    assert list(packed.index) == ["surf"], "the runs of borg wrote a table, and a row is of the runs without one"
    assert packed.loc["surf", ["fitted_low", "fitted_high"]].tolist() == [4, 4], "both runs shared a node with two more"
    assert packed.loc["surf", ["current_low", "current_high"]].tolist() == [8, 8], "the memory of the node holds eight"
    assert list(packed["core_limit"]) == [16]


def test_the_packing_names_the_two_models_as_the_paper_does(tmp_path):
    figure = packing.render(dispatched(tmp_path))

    assert [text.get_text() for text in figure.legends[0].get_texts()] == ["Proposed model", "Old model", "Core limit"]
    assert [row.get_text() for row in figure.axes[1].get_yticklabels()] == ["Academic trace"], "a row is a trace, whatever its table"


def test_the_runs_on_a_node_are_not_computed_when_the_server_packed_by_another_rule(tmp_path):
    sent = dispatched(tmp_path).store.dispatched("web-dispatch-large")
    with_more_headroom = sent.executions.assign(memory_request_mb=sent.executions["memory_request_mb"] + 100)

    with pytest.raises(ValueError, match="2 of the 2 executions asked for another amount of memory"):
        packing.runs_on_a_node(replace(sent, executions=with_more_headroom), alone_frame())


def test_a_range_of_runs_is_spelled_only_when_it_is_one():
    assert [packing.spelled(15, 16), packing.spelled(8, 8)] == ["15–16", "8"]


def test_one_after_another_the_runs_of_a_dispatch_take_the_time_that_each_took_alone(tmp_path):
    sent = dispatched(tmp_path).store.dispatched("web-dispatch-large")

    table = total_time.hours(sent, alone_frame())

    assert table.loc["Sequential"].mul(3600).round(6).to_dict() == {"hours": 620.0, "low": 600.0, "high": 640.0}, (
        "two runs of surf at the mean of its three seeds, and two of borg with a table at its time without one"
    )
    assert table.loc["Dispatcher"].mul(3600).round(6).to_dict() == {"hours": 270.0, "low": 270.0, "high": 270.0}


def test_the_total_time_is_refused_when_a_run_of_the_dispatch_was_never_measured_alone(tmp_path):
    sent = dispatched(tmp_path).store.dispatched("web-dispatch-large")
    surf_alone = alone_frame().query("trace == 'surf'")
    on_other_hosts = pd.DataFrame([row("borg", hosts=64, tables="NONE")])

    with pytest.raises(ValueError, match="2 of the 4 runs of the dispatch were not measured alone"):
        total_time.hours(sent, pd.concat([surf_alone, on_other_hosts]))


def test_a_duration_is_given_in_hours_and_below_an_hour_in_minutes():
    assert [total_time.duration(hours) for hours in (36.0, 1.0, 0.78)] == ["36 h", "1 h", "47 min"]


def test_the_packing_is_not_drawn_for_a_dispatch_that_could_not_read_the_executions(tmp_path, capsys):
    dispatched(tmp_path, administrator=False)

    assert cli.main(["figures", "dispatcher/packing", "--results", str(tmp_path)]) == 1
    assert "packing: not drawn. The executions and the capacity of the platform are written only for an administrator" in (
        capsys.readouterr().out
    )


def test_the_figures_of_an_experiment_go_to_its_own_directory_of_the_results_root(tmp_path, capsys):
    dispatched(tmp_path)

    assert cli.main(["figures", "dispatcher", "--results", str(tmp_path)]) == 0

    drawn = sorted(file.name for file in (tmp_path / "figures" / "dispatcher").iterdir())
    assert drawn == ["packing.pdf", "packing.png", "total-time.pdf", "total-time.png"]


def test_a_figure_waits_for_every_part_that_it_reads(tmp_path, capsys):
    write_dispatch(Store(tmp_path).directory("web-dispatch-large"))

    assert cli.main(["figures", "dispatcher", "--results", str(tmp_path)]) == 0

    said = capsys.readouterr().out
    assert "packing: skipped, no results of syn-test-failures" in said and "total-time: skipped, no results of syn-test-failures" in said
    assert not (tmp_path / "figures").exists()


def test_without_a_name_the_figures_of_every_experiment_are_drawn_and_those_without_results_are_named(tmp_path, capsys):
    dispatched(tmp_path)

    assert cli.main(["figures", "--results", str(tmp_path)]) == 0

    said = capsys.readouterr().out
    assert "terms: skipped, no results of syn-shape, syn-shape-replay" in said
    assert "real-traces: skipped, no results of" in said and "syn-test-min-memory-replay" in said
    assert (tmp_path / "figures" / "dispatcher" / "packing.pdf").exists()


def test_a_figure_that_was_asked_for_by_name_and_has_no_results_fails(tmp_path, capsys):
    assert cli.main(["figures", "model-shape/slowdown", "--results", str(tmp_path)]) == 1
    assert "slowdown: skipped, no results of min-memory" in capsys.readouterr().out


def test_a_figure_that_an_experiment_does_not_have_is_refused_with_those_it_has(tmp_path, capsys):
    assert cli.main(["figures", "dispatcher/terms", "--results", str(tmp_path)]) == 1
    assert "dispatcher has no figure 'terms'. Its figures are: packing, total-time." in capsys.readouterr().err


def test_figures_are_drawn_of_an_experiment_and_not_of_one_of_its_parts(tmp_path, capsys):
    assert cli.main(["figures", "min-memory", "--results", str(tmp_path)]) == 1
    assert "There is no experiment 'min-memory'. The experiments are: model-shape, model-evaluation, dispatcher." in (
        capsys.readouterr().err
    )


def test_a_figure_is_written_in_the_formats_that_were_asked_for(tmp_path):
    dispatched(tmp_path)

    assert cli.main(["figures", "dispatcher/packing", "--results", str(tmp_path), "--format", "png"]) == 0

    assert sorted(file.name for file in (tmp_path / "figures" / "dispatcher").iterdir()) == ["packing.png"]


def test_pgf_is_refused_in_plain_words_on_a_machine_without_latex(tmp_path, monkeypatch, capsys):
    dispatched(tmp_path)
    monkeypatch.setattr(shutil, "which", lambda program: None)

    assert cli.main(["figures", "dispatcher/packing", "--results", str(tmp_path), "--format", "pgf"]) == 1

    assert "A PGF figure needs pdflatex" in capsys.readouterr().err
    assert not (tmp_path / "figures").exists()


@pytest.mark.skipif(shutil.which(style.LATEX) is None, reason="PGF needs pdflatex")
@pytest.mark.parametrize("figure", EVERY_FIGURE, ids=lambda figure: figure.NAME)
def test_every_figure_is_written_as_pgf_with_its_text_in_the_sans_serif_font_of_the_document(figure, study, tmp_path):
    assert catalogue.draw([figure], study, tmp_path, formats=["pgf"])

    picture = (tmp_path / f"{figure.NAME}.pgf").read_text()
    assert "\\begin{pgfpicture}" in picture and "\\sffamily" in picture
