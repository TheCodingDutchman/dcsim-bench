import math
from pathlib import Path
from types import SimpleNamespace

import pandas as pd
import pytest
from factory import SEARCH_MINIMUM, SEARCH_RISE, grid_frame, old_format, row, search_frame, write_csv
from matplotlib.image import imread

from dcsim_bench_plots import cli, figures
from dcsim_bench_plots.data import Dataset, derive, reference_points
from dcsim_bench_plots.figures import (
    components,
    composition,
    cores,
    export,
    failures,
    fit,
    footprint,
    headroom,
    heap,
    heap_matrix,
    memory,
    minimum,
    slowdown,
    throughput,
    timeline,
    topology,
)

SHARES = {"LOADING": 0.15, "SIMULATING": 0.55, "COLLECTING": 0.05, "WRITING": 0.2, "OTHER": 0.05}

# Two figures draw only the runs of searches, and composition needs histograms; the plain dataset has neither
OF_SEARCHES = [minimum, slowdown]
WITHOUT_HISTOGRAMS = [figure for figure in figures.ALL if figure.NAME != "composition" and figure not in OF_SEARCHES]


def dataset(histograms: dict | None = None, repeats: int = 1) -> Dataset:
    measurements = derive(grid_frame(repeats=repeats))

    timeline = pd.DataFrame(
        {
            "t_s": [0.0, 1.0, 2.0, 3.0],
            "kind": ["rss", "heap_after_gc", "rss", "heap_after_gc"],
            "mb": [120.0, 60.0, 400.0, 150.0],
        }
    )
    timelines = {f"{point}-1": timeline for point in reference_points(measurements)["point"]}

    shares = pd.DataFrame({"component": list(SHARES), "share": list(SHARES.values())})
    components = {f"{point}-1": shares for point in measurements["point"].unique()}

    return Dataset(measurements, timelines, {}, components, histograms or {})


@pytest.mark.parametrize("figure", WITHOUT_HISTOGRAMS, ids=lambda figure: figure.NAME)
def test_every_figure_renders_a_pdf_and_a_png(figure, tmp_path):
    path = figure.render(dataset(), tmp_path)

    assert path is not None
    assert path.suffix == ".pdf" and path.exists()
    assert path.with_suffix(".png").exists()


@pytest.mark.parametrize("figure", WITHOUT_HISTOGRAMS, ids=lambda figure: figure.NAME)
def test_every_figure_renders_when_points_were_repeated(figure, tmp_path):
    assert figure.render(dataset(repeats=2), tmp_path) is not None


def test_composition_is_skipped_without_histograms(tmp_path):
    assert composition.render(dataset(), tmp_path) is None


def test_composition_groups_jvm_array_descriptors_with_the_fragments():
    histogram = pd.DataFrame(
        {
            "class": ["[J", "[D", "[Ljava.lang.Object;", "org.opendc.simulator.compute.workload.trace.TraceFragment"],
            "count": [1, 1, 1, 1],
            "bytes": [100, 50, 10, 5],
        }
    )

    groups = composition.heap_groups(histogram)

    assert groups["fragment arrays"] == 155
    assert groups["other"] == 10


def test_composition_shares_the_listed_heap_among_the_kinds():
    histogram = pd.DataFrame({"class": ["[J", "[B"], "count": [1, 1], "bytes": [300, 100]})
    stems = [f"{point}-1" for point in reference_points(derive(grid_frame()))["point"]]

    table = composition.heap_shares(dataset({stem: histogram for stem in stems}))

    assert table.loc["surf", "fragment arrays"] == 75.0
    assert table.loc["surf", "byte arrays"] == 25.0
    assert table.loc["surf", "export"] == 0.0


def test_cores_reads_each_trace_at_its_reference_point():
    table = cores.cores_by_group(derive(grid_frame(("surf",))))

    assert list(table.index) == ["surf"]
    assert table.loc["surf", "cpu_simulation_s"] == 5.0 / 5.0, "a slower run off the reference point would lower it"
    assert table.loc["surf", "cpu_gc_s"] == 2.0 / 5.0


def test_export_points_keep_the_interval_and_table_axes_only():
    points = export.export_points(derive(grid_frame(("surf",))))

    assert set(points["hosts"]) == {16}, (
        "a host point grows the simulation as well, so it says nothing about export alone"
    )
    assert set(points["export_interval_s"]) == {60, 300}


def test_export_settings_run_from_no_export_to_the_finest_interval():
    points = export.export_points(derive(grid_frame(("surf",))))

    assert export.ordered_settings(points) == [
        "no export",
        "host table, 5 min",
        "all tables, 5 min",
        "all tables, 1 min",
    ]


def test_fit_divides_the_prediction_by_the_measured_time_and_the_needed_heap_of_each_setting():
    runs = [
        row(heap_mb=4096, wall_s=5.0, heap_after_gc_peak_mb=150.0),
        row(heap_mb=1024, wall_s=6.0, heap_after_gc_peak_mb=120.0),
        row(heap_mb=256, exit_reason="OOM", exit_code=3, wall_s=2.0),
        row(tables="NONE", exit_reason="SIMULATION_ERROR", exit_code=21),
        row(sample_fraction=0.1),
    ]

    table = fit.predicted_over_measured(derive(pd.DataFrame(runs)))

    assert len(table) == 1, "a failed run has no measurement, and a sampled run spins on duplicate tasks"
    setting = table.iloc[0]
    assert setting["time_ratio"] == pytest.approx(21.0 / 5.5), "the median of the finished runs"
    assert setting["heap_ratio"] == pytest.approx(280.0 / 120.0), "a roomier heap leaves garbage in its peak"
    assert setting["exporting"] and not setting["censored"]


def test_fit_keeps_a_setting_killed_at_the_time_limit_as_a_censored_time_without_a_heap():
    killed_run = row(export_interval_s=60, exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0)
    frame = derive(pd.DataFrame([row(), killed_run]))

    table = fit.predicted_over_measured(frame)
    killed = table[table["censored"]].iloc[0]

    assert len(table) == 2
    assert killed["time_ratio"] == pytest.approx(21.0 / 1800.0) and math.isnan(killed["heap_ratio"])


def test_fit_takes_the_needed_heap_of_a_search_from_the_smallest_heap_that_finished():
    table = fit.predicted_over_measured(searched(("surf",)).measurements)

    assert table["heap_ratio"].item() == pytest.approx(280 / 175), "the bisection finished at 280, 210 and 175"
    assert not table["exporting"].item()


def test_fit_is_skipped_without_a_finished_run_of_a_whole_trace(tmp_path):
    frame = derive(
        pd.DataFrame(
            [
                row(exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0),
                row(sample_fraction=0.1),
            ]
        )
    )

    assert fit.render(Dataset(frame, {}, {}, {}, {}), tmp_path) is None


def test_failures_divide_the_wall_time_by_that_of_the_reference_failure_model():
    runs = [
        row(heap_mb=4096, wall_s=10.0),
        row(heap_mb=1024, wall_s=12.0),
        row(heap_mb=4096, failure_model="g5k", wall_s=22.0),
        row(heap_mb=1024, failure_model="g5k", wall_s=22.0),
        row(heap_mb=256, failure_model="g5k", exit_reason="OOM", exit_code=3, wall_s=2.0),
        row(tables="NONE", wall_s=5.0),
        row(tables="NONE", failure_model="g5k", wall_s=2.5),
        row(hosts=64, failure_model="g5k", wall_s=9.0),
    ]

    table = failures.wall_by_failure(derive(pd.DataFrame(runs))).set_index(["hosts", "tables"])

    assert set(table["failure_model"]) == {"g5k"}, "the reference failure model has no cell of its own"
    assert table.loc[(16, "ALL"), "ratio"] == pytest.approx(22.0 / 11.0), "the medians over the heaps that finished"
    assert table.loc[(16, "NONE"), "ratio"] == pytest.approx(0.5)
    assert (64, "ALL") not in table.index, "without a run under the reference failure model there is no ratio"


def test_failures_name_a_prefab_with_the_hours_between_its_failures():
    assert failures.model_labels(["Lanl05Exp", "g5k"]) == ["Lanl05Exp, 1,780 h", "g5k"]


def test_failures_are_skipped_for_a_grid_with_one_failure_model(tmp_path):
    frame = grid_frame()
    one_model = derive(frame[frame["failure_model"] == "nofail"])

    assert failures.render(Dataset(one_model, {}, {}, {}, {}), tmp_path) is None


def test_components_pairs_each_trace_with_and_without_export_where_a_recording_was_read():
    table = components.component_shares(dataset()).set_index(["trace", "exporting"])

    assert set(table.index) == {("surf", True), ("surf", False), ("borg", True), ("borg", False)}
    assert table.loc[("surf", True), "WRITING"] == 0.2 and table.loc[("surf", False), "COLLECTING"] == 0.05
    assert (table.sum(axis=1) - 1.0).abs().max() < 1e-9


def test_components_skips_a_run_without_a_recording():
    data = dataset()
    data.components.clear()

    assert components.component_shares(data).empty
    assert components.render(data, Path("unused")) is None


def test_throughput_pairs_each_trace_with_and_without_export():
    table = throughput.rates(derive(grid_frame(("surf",)))).set_index("exporting")

    assert table.loc[True, "days_per_s"] == pytest.approx(7.0 / 5.0)
    assert table.loc[False, "days_per_s"] == pytest.approx(7.0 / 3.5)
    assert table.loc[True, "fragments_per_s"] == pytest.approx(2_323_475 / 5.0)


def test_cli_renders_the_other_figures_when_one_fails(tmp_path, monkeypatch, capsys):
    write_csv(grid_frame(), tmp_path / "measurements.csv")
    rendered = []
    broken = SimpleNamespace(NAME="broken", render=lambda data, out: 1 / 0)
    fine = SimpleNamespace(NAME="fine", render=lambda data, out: rendered.append(out) or out / "fine.pdf")
    monkeypatch.setattr(cli, "ALL", (broken, fine))

    status = cli.main([str(tmp_path), str(tmp_path / "figures")])

    assert status == 1
    assert rendered == [tmp_path / "figures"]
    assert "ZeroDivisionError" in capsys.readouterr().err


def test_cli_refuses_the_measurements_of_an_older_dcsim_bench_in_plain_words(tmp_path, capsys):
    old_format(grid_frame().head(3)).to_csv(tmp_path / "measurements.csv", index=False)

    status = cli.main([str(tmp_path), str(tmp_path / "figures")])

    printed = capsys.readouterr().err
    assert status == 1
    assert "older dcsim-bench" in printed and "Traceback" not in printed


def test_cli_refuses_a_directory_that_mixes_grids_once_and_in_plain_words(tmp_path, capsys):
    write_csv(pd.DataFrame([row(), row(hosts=64, reference=True)]), tmp_path / "measurements.csv")

    status = cli.main([str(tmp_path), str(tmp_path / "figures")])

    printed = capsys.readouterr().err
    assert status == 1
    assert printed.count("output directory of its own") == 1 and "Traceback" not in printed


def test_composition_renders_from_a_histogram(tmp_path):
    histogram = pd.DataFrame(
        {
            "class": [
                "org.opendc.simulator.compute.workload.trace.TraceFragment",
                "long[]",
                "org.opendc.simulator.compute.SimHost",
                "int[]",
            ],
            "count": [1000, 50, 10, 500],
            "bytes": [48_000, 8_000_000, 20_000, 200_000],
        }
    )
    stems = [f"{point}-1" for point in reference_points(derive(grid_frame()))["point"]]

    path = composition.render(dataset({stem: histogram for stem in stems}), tmp_path)

    assert path is not None and path.exists()


def test_headroom_measures_unused_predicted_heap_over_serial_uncapped_runs():
    frame = derive(
        pd.DataFrame(
            [
                row(collector="SERIAL", heap_after_gc_peak_mb=210.0),
                row(collector="SERIAL", repeat=2, heap_after_gc_peak_mb=140.0),
                row(heap_after_gc_peak_mb=20.0),
                row(collector="G1", heap_after_gc_peak_mb=20.0),
                row(collector="SERIAL", heap_mb=1024, heap_after_gc_peak_mb=20.0),
                row(
                    collector="SERIAL",
                    repeat=3,
                    exit_code=21,
                    exit_reason="SIMULATION_ERROR",
                    heap_after_gc_peak_mb=20.0,
                ),
                row("borg", collector="SERIAL", heap_after_gc_peak_mb=350.0),
            ]
        )
    )

    shares = headroom.unused_share(frame)

    ignored = "the JVM's own choice, G1, a smaller heap and a failed run say nothing about the need"
    assert shares["surf"] == pytest.approx(37.5), ignored
    assert shares["borg"] == pytest.approx(-25.0), "a trace that needed more than predicted goes below zero"


def test_footprint_pairs_live_heap_with_resident_memory_per_collector():
    frame = derive(
        pd.DataFrame(
            [
                row(),
                row(collector="SERIAL", heap_after_gc_peak_mb=150.0, rss_peak_mb=600.0),
                row(collector="G1", heap_after_gc_peak_mb=160.0, rss_peak_mb=6000.0),
            ]
        )
    )

    table = footprint.resident_and_live(frame).set_index("collector")

    assert list(table.index) == ["SERIAL", "G1"], "the JVM's own choice is not a collector of its own"
    assert table.loc["G1", "resident_mb"] == 6000.0 and table.loc["G1", "live_mb"] == 160.0
    assert table.loc["SERIAL", "resident_mb"] == 600.0
    assert table.loc["SERIAL", "ratio"] == 4.0 and table.loc["G1", "ratio"] == 37.5


def test_footprint_draws_the_parallel_collector_too(tmp_path):
    frame = derive(pd.DataFrame([row(), row(collector="PARALLEL", heap_after_gc_peak_mb=150.0, rss_peak_mb=450.0)]))

    table = footprint.resident_and_live(frame)

    assert list(table["collector"]) == ["PARALLEL"] and table["ratio"].iloc[0] == 3.0
    assert footprint.render(Dataset(frame, {}, {}, {}, {}), tmp_path) is not None, "a grid may name any collector"


def test_topology_keeps_the_host_axis_in_host_order():
    table = topology.time_by_hosts(derive(grid_frame(("surf",))))

    assert list(table["hosts"]) == [16, 64]
    assert list(table["wall_s"]) == [5.0, 7.0]
    assert table["finished"].all()


def test_topology_and_export_keep_a_killed_run_flagged_and_drop_other_failures():
    frame = derive(
        pd.DataFrame(
            [
                row(),
                row(hosts=64, exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0, output_bytes=0),
                row(hosts=256, exit_reason="OOM", exit_code=3, wall_s=2.0, output_bytes=0),
                row(export_interval_s=60, exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0, output_bytes=0),
            ]
        )
    )

    hosts = topology.time_by_hosts(frame)
    settings = export.export_points(frame)

    assert list(hosts["hosts"]) == [16, 64] and list(hosts["finished"]) == [True, False]
    finished = settings.set_index("setting")["finished"]
    assert set(settings["setting"]) == {"all tables, 5 min", "all tables, 1 min"}
    assert finished["all tables, 5 min"] and not finished["all tables, 1 min"]


def test_heap_follows_each_trace_from_its_smallest_heap_to_its_largest():
    table = heap.time_by_heap(derive(grid_frame()))

    surf = table[table["trace"] == "surf"]
    assert list(table["trace"]) == ["borg"] * 3 + ["surf"] * 3
    assert list(table["heap_mb"]) == [256, 1024, 4096] * 2, "the heap axis alone: every other setting stays put"
    assert list(surf["wall_s"]) == [2.0, 6.0, 5.0]
    assert list(surf["gc_pause_s"].iloc[1:]) == pytest.approx([1.2, 0.3])


def test_heap_marks_a_run_that_ran_out_of_memory_or_was_killed_and_drops_other_failures():
    frame = derive(
        pd.DataFrame(
            [
                row(),
                row(heap_mb=1024, exit_reason="SIMULATION_ERROR", exit_code=21),
                row(heap_mb=512, exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0),
                row(heap_mb=256, exit_reason="OOM", exit_code=3, wall_s=2.0),
            ]
        )
    )

    table = heap.time_by_heap(frame)

    assert list(table["heap_mb"]) == [256, 512, 4096]
    assert list(table["exit_reason"]) == ["OOM", "TIMEOUT", "OK"]
    assert list(table["wall_s"]) == [2.0, 1800.0, 5.0]
    assert list(table["gc_pause_s"].isna()) == [True, True, False], "an unfinished run has no whole pause time"


def test_heap_sizes_are_labelled_in_the_largest_unit_that_fits():
    labels = [heap.heap_label(megabytes) for megabytes in (256, 1000, 1024, 1536, 4096, 65536)]

    assert labels == ["256M", "1000M", "1G", "1.5G", "4G", "64G"]


def test_heap_is_skipped_when_one_heap_size_was_measured(tmp_path):
    frame = grid_frame()
    one_heap = derive(frame[frame["heap_mb"] == 4096])

    assert heap.render(Dataset(one_heap, {}, {}, {}, {}), tmp_path) is None


def test_heap_keeps_its_shape_when_a_run_without_collections_meets_pauses_decades_apart(tmp_path):
    runs = [row(gc_pause_s=0.0), row(heap_mb=1024, gc_pause_s=0.4), row(heap_mb=256, gc_pause_s=60.0)]
    frame = derive(pd.DataFrame(runs))

    path = heap.render(Dataset(frame, {}, {}, {}, {}), tmp_path)

    height, width = imread(path.with_suffix(".png")).shape[:2]
    assert height < width, "a mark at zero has no place on a logarithmic axis and stretches the picture down to it"


def test_timeline_names_the_traces_whose_reference_run_was_killed():
    frame = derive(pd.DataFrame([row(), row("borg", exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0)]))

    assert timeline.killed_references(Dataset(frame, {}, {}, {}, {})) == {"borg"}


def test_timeline_drops_the_resident_sample_read_after_the_process_exited():
    series = pd.DataFrame(
        {
            "t_s": [0.0, 1.0, 2.0, 2.2],
            "kind": ["rss", "heap_after_gc", "rss", "rss"],
            "mb": [100.0, 60.0, 400.0, 0.0],
        }
    )

    cleaned = timeline.without_exit_sample(series)

    assert list(cleaned["mb"]) == [100.0, 60.0, 400.0]


def searched(traces: tuple[str, ...] = ("surf", "borg")) -> Dataset:
    return Dataset(derive(search_frame(traces)), {}, {}, {}, {})


@pytest.mark.parametrize("figure", [*OF_SEARCHES, memory], ids=lambda figure: figure.NAME)
def test_the_figures_of_a_search_render_a_pdf_and_a_png(figure, tmp_path):
    path = figure.render(searched(), tmp_path)

    assert path is not None and path.exists()
    assert path.with_suffix(".png").exists()


@pytest.mark.parametrize("figure", OF_SEARCHES, ids=lambda figure: figure.NAME)
def test_the_figures_of_a_search_are_skipped_for_a_grid(figure, tmp_path):
    assert figure.render(dataset(), tmp_path) is None


def test_minimum_gathers_the_searches_of_a_trace_and_hosts_into_one_row():
    # A second search of surf, with failures: from 280 it tries 140, 210 and 245, and logs 227
    needs_more = {280: "OK", 140: "OOM", 210: "OOM", 245: "OK"}
    with_failures = [
        row("surf", heap_mb=heap, tables="NONE", failure_model="g5k", exit_reason=ending)
        for heap, ending in needs_more.items()
    ]
    frame = derive(pd.concat([search_frame(("surf", "borg")), pd.DataFrame(with_failures)]))

    rows = minimum.search_rows(frame).set_index("label")

    assert list(rows.index) == ["surf, 16 hosts", "borg, 16 hosts"], "the smallest trace comes first"
    assert rows.loc["surf, 16 hosts", ["searches", "lowest_mb", "highest_mb"]].tolist() == [2, SEARCH_MINIMUM, 227]
    assert rows.loc["surf, 16 hosts", "closest"] == pytest.approx(280 / 227)
    assert rows.loc["surf, 16 hosts", "farthest"] == pytest.approx(280 / SEARCH_MINIMUM)
    assert rows.loc["borg, 16 hosts", "searches"] == 1


def test_minimum_marks_each_heap_once_for_every_way_a_run_under_it_ended():
    tried = minimum.heaps_tried(searched(("surf",)).measurements)

    assert len(tried) == len(tried.drop_duplicates(["heap_mb", "exit_reason"]))
    assert set(tried.loc[tried["exit_reason"] == "OOM", "heap_mb"]) == {140}


def test_slowdown_measures_each_run_against_the_run_at_the_prediction():
    table = slowdown.costs(searched(("surf",)).measurements)

    by_heap = table.set_index("heap_mb")
    assert by_heap.loc[280, "wall_ratio"] == 1.0 and by_heap.loc[280, "cpu_ratio"] == 1.0
    assert by_heap.loc[164, "wall_ratio"] == pytest.approx(6.0 / 5.0)
    assert by_heap.loc[164, "cpu_ratio"] == pytest.approx(30.0 / 12.0)
    assert by_heap.loc[140, "exit_reason"] == "OOM" and by_heap.loc[140, "heap_vs_smallest"] < 1
    assert by_heap.loc[min(SEARCH_RISE), "heap_vs_smallest"] == 1.0, "the smallest heap that finished"


def test_slowdown_takes_the_median_over_the_searches_at_each_step_of_the_heap():
    steps = slowdown.typical_costs(slowdown.costs(searched(("surf",)).measurements))

    first = steps.iloc[0]
    assert first["step"] == 1.0 and first["searches"] == 1
    assert first["wall_ratio_median"] == pytest.approx(6.0 / 5.0)
    assert first["cpu_ratio_median"] == pytest.approx(30.0 / 12.0)
    assert steps["step"].max() <= slowdown.FARTHEST + slowdown.STEP, "beyond it a search has only its roomiest run"
    assert slowdown.slowed_traces(steps) == ["surf"]


def test_memory_takes_the_median_and_range_over_the_finished_runs_of_a_trace_and_heap():
    runs = [
        row(heap_mb=4096, rss_peak_mb=600.0),
        row(heap_mb=4096, hosts=64, rss_peak_mb=900.0),
        row(heap_mb=4096, hosts=128, rss_peak_mb=700.0),
        row(heap_mb=1024, rss_peak_mb=300.0),
        row(heap_mb=256, exit_reason="OOM", exit_code=3, rss_peak_mb=280.0),
        row("borg", heap_mb=4096, rss_peak_mb=800.0),
    ]

    table = memory.memory_by_heap(derive(pd.DataFrame(runs))).set_index(["trace", "heap_mb"])

    assert list(table.index) == [("surf", 1024), ("surf", 4096)], "a failed run and a trace with one heap say nothing"
    resident = table.loc[("surf", 4096), ["rss_peak_mb_median", "rss_peak_mb_min", "rss_peak_mb_max"]]
    assert resident.tolist() == [700.0, 600.0, 900.0]


def test_memory_draws_the_minimum_of_a_trace_only_where_it_was_searched():
    minimums = memory.minimum_by_trace(searched().measurements)

    assert minimums.to_dict() == {"borg": SEARCH_MINIMUM, "surf": SEARCH_MINIMUM}
    assert memory.minimum_by_trace(derive(grid_frame())).empty


def test_heap_matrix_compares_each_run_with_the_median_of_its_row():
    runs = [
        row(heap_mb=4096, wall_s=10.0),
        row(heap_mb=1024, wall_s=12.0),
        row(heap_mb=512, wall_s=40.0),
        row(heap_mb=256, exit_reason="OOM", exit_code=3, wall_s=2.0),
        row(heap_mb=4096, tables="NONE", wall_s=1.0),
    ]

    table = heap_matrix.wall_by_heap(derive(pd.DataFrame(runs))).set_index(["tables", "heap_mb"])

    assert list(table.index) == [("ALL", 4096), ("ALL", 1024), ("ALL", 512), ("ALL", 256)], "one heap is not a row"
    assert table.loc[("ALL", 512), "row_wall_s"] == 12.0, "the median of the finished runs alone"
    assert table.loc[("ALL", 512), "ratio"] == pytest.approx(40.0 / 12.0)
    assert math.isnan(table.loc[("ALL", 256), "ratio"])


def test_heap_matrix_gathers_the_settings_of_a_trace_and_hosts_into_one_row():
    runs = [
        row(heap_mb=4096, wall_s=10.0),
        row(heap_mb=1024, wall_s=12.0),
        row(heap_mb=256, exit_reason="OOM", exit_code=3, wall_s=2.0),
        row(heap_mb=4096, tables="NONE", wall_s=4.0),
        row(heap_mb=1024, tables="NONE", wall_s=8.0),
        row(heap_mb=256, tables="NONE", exit_reason="OOM", exit_code=3, wall_s=2.0),
    ]
    frame = derive(pd.DataFrame(runs))
    table = heap_matrix.wall_by_heap(frame)

    cells = heap_matrix.cells(table).set_index("heap_mb")
    rows = heap_matrix.rows_in_order(table, frame)

    assert cells.loc[1024, ["points", "finished"]].tolist() == [2, 2]
    assert cells.loc[1024, "ratio"] == pytest.approx((12.0 / 11.0 + 8.0 / 6.0) / 2), "the median of both settings"
    assert cells.loc[256, "finished"] == 0 and cells.loc[256, "ending"] == "OOM"
    assert pd.isna(cells.loc[4096, "ending"]), "every run under this heap finished"
    assert list(rows["label"]) == ["surf, 16 hosts"]
    assert rows.loc[0, ["fastest_s", "slowest_s"]].tolist() == [6.0, 11.0]
    assert rows.loc[0, "slowest_ratio"] == pytest.approx(8.0 / 6.0)


def test_heap_matrix_is_skipped_for_a_search(tmp_path):
    assert heap_matrix.render(searched(), tmp_path) is None
