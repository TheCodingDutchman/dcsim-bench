import math

import pandas as pd
import pytest
from factory import AXES, REFERENCE, grid_frame, old_format, row, write_csv, write_rows

from dcsim_bench_plots.data import SETTINGS, axis, derive, load, reference_points


def test_time_ratio_is_blank_for_a_killed_run():
    frame = derive(pd.DataFrame([row(), row(heap_mb=256, exit_reason="OOM", wall_s=2.0)]))

    ok, killed = frame.iloc[0], frame.iloc[1]
    assert ok["time_ratio"] == ok["wall_s"] / ok["predicted_seconds"]
    assert math.isnan(killed["time_ratio"])
    assert bool(killed["killed"]) and not bool(ok["killed"])


def test_export_rows_are_zero_without_tables():
    frame = derive(pd.DataFrame([row(), row(tables="NONE")]))

    assert frame.iloc[0]["export_rows"] == 16 * 604_800.0 / 300
    assert frame.iloc[1]["export_rows"] == 0


def test_cores_are_cpu_over_wall():
    frame = derive(pd.DataFrame([row(cpu_total_s=12.0, wall_s=5.0)]))

    assert frame.iloc[0]["cores"] == 2.4


def test_a_run_is_uncapped_under_the_largest_heap_of_its_trace():
    frame = derive(pd.DataFrame([row(hosts=64), row(hosts=64, heap_mb=1024), row("borg", heap_mb=1024)]))

    assert list(frame["uncapped"]) == [True, False, True], "read from the heaps that ran, not from the reference flag"


def test_heap_ratio_compares_uncapped_runs_only():
    frame = derive(pd.DataFrame([row(), row(heap_mb=1024)]))

    assert frame.iloc[0]["heap_ratio"] == 150.0 / 280.0
    assert math.isnan(frame.iloc[1]["heap_ratio"]), "a run under a smaller heap cannot show the true peak"


def test_the_reference_point_is_the_flagged_run_under_the_largest_heap():
    frame = derive(grid_frame())

    reference = reference_points(frame).set_index("trace")

    assert sorted(reference.index) == ["borg", "surf"]
    for setting in SETTINGS:
        assert set(reference[setting]) == {REFERENCE[setting]}


def test_an_unflagged_run_under_a_larger_heap_is_not_the_reference_point():
    frame = derive(pd.DataFrame([row(heap_mb=256), row(heap_mb=1024), row(hosts=64, heap_mb=8192)]))

    reference = reference_points(frame)

    assert reference["heap_mb"].item() == 1024 and reference["hosts"].item() == 16


def test_a_trace_without_a_flagged_run_has_no_reference_point_and_is_on_no_axis():
    frame = derive(pd.DataFrame([row(), row(hosts=64), row("borg", hosts=64), row("borg", hosts=256)]))

    assert list(reference_points(frame)["trace"]) == ["surf"]
    assert set(axis(frame, "hosts")["trace"]) == {"surf"}


def test_flagged_runs_of_grids_with_different_first_values_are_refused():
    frame = derive(pd.DataFrame([row(), row(hosts=64, reference=True), row("borg")]))

    with pytest.raises(ValueError, match="surf.*hosts.*directory"):
        reference_points(frame)


@pytest.mark.parametrize("setting", SETTINGS)
def test_axis_is_the_reference_point_and_the_other_values_of_one_setting(setting):
    frame = derive(grid_frame(("surf",)))

    points = axis(frame, setting)

    assert sorted(points[setting]) == sorted(AXES[setting]), "one point per value of the axis and nothing else"
    for other in SETTINGS:
        if other != setting:
            assert set(points[other]) == {REFERENCE[other]}, f"a point that also changes {other} is not on the axis"


def test_axis_leaves_out_a_point_that_changes_two_settings():
    frame = derive(pd.DataFrame([row(), row(hosts=64), row(export_interval_s=60), row(hosts=64, export_interval_s=60)]))

    interval_axis = axis(frame, "export_interval_s")

    assert sorted(interval_axis["export_interval_s"]) == [60, 300]
    assert list(interval_axis["hosts"].unique()) == [16]


def test_axis_reads_each_trace_around_its_own_reference_point():
    borg = [row("borg", hosts=64, reference=True), row("borg", hosts=64, tables="NONE"), row("borg", tables="NONE")]
    frame = derive(pd.DataFrame([row(), row(tables="NONE"), *borg]))

    tables = axis(frame, "tables").set_index("trace")

    assert list(tables.loc["surf", "hosts"]) == [16, 16]
    assert list(tables.loc["borg", "hosts"]) == [64, 64], "a workload with its own host counts starts from its first"


def test_repeats_collapse_to_one_row_per_point_on_an_axis():
    frame = derive(grid_frame(("surf",), repeats=2))

    hosts = axis(frame, "hosts")

    assert sorted(hosts["hosts"]) == [16, 64]
    assert hosts.loc[hosts["hosts"] == 16, "wall_s"].item() == pytest.approx(5.25), "the median of 5.0 and 5.5"
    assert list(hosts["repeat"]) == [1, 1], "the first repeat names the per-point files"
    assert len(reference_points(frame)) == 1


def test_load_prefers_the_row_files_over_a_stale_merged_csv(tmp_path):
    frame = grid_frame(("surf",)).head(6)
    write_rows(frame, tmp_path)
    write_csv(frame.head(2), tmp_path / "measurements.csv")

    dataset = load(tmp_path)

    assert len(dataset.measurements) == len(frame)


@pytest.mark.parametrize("missing", ["reference", *[setting for setting in SETTINGS if setting != "seed"]])
def test_load_skips_a_row_file_that_lacks_a_column_of_the_grid(missing, tmp_path):
    write_rows(pd.DataFrame([row(), row(tables="NONE")]), tmp_path)
    pd.DataFrame([row(hosts=64)]).drop(columns=missing).to_csv(tmp_path / "rows" / "incomplete-1.csv", index=False)

    dataset = load(tmp_path)

    assert list(dataset.measurements["hosts"]) == [16, 16]


def test_a_run_from_before_the_seed_axis_ran_from_seed_zero(tmp_path):
    write_rows(pd.DataFrame([row(), row(tables="NONE")]).drop(columns="seed"), tmp_path)

    dataset = load(tmp_path)

    assert list(dataset.measurements["seed"]) == [0, 0]


def test_load_skips_the_row_files_of_an_older_dcsim_bench(tmp_path):
    write_rows(pd.DataFrame([row(), row(tables="NONE")]), tmp_path)
    old = old_format(pd.DataFrame([row(hosts=64)]))
    old.to_csv(tmp_path / "rows" / "surf-h64-i5m-all-s1.0-default-measure-1.csv", index=False)

    dataset = load(tmp_path)

    assert list(dataset.measurements["hosts"]) == [16, 16]


def test_load_reads_the_merged_csv_when_no_row_file_is_current(tmp_path):
    (tmp_path / "rows").mkdir()
    old = old_format(pd.DataFrame([row(hosts=64)]))
    old.to_csv(tmp_path / "rows" / "surf-h64-i5m-all-s1.0-default-measure-1.csv", index=False)
    write_csv(pd.DataFrame([row(), row(tables="NONE")]), tmp_path / "measurements.csv")

    dataset = load(tmp_path)

    assert list(dataset.measurements["hosts"]) == [16, 16]


def test_load_refuses_the_merged_csv_of_an_older_dcsim_bench_in_plain_words(tmp_path):
    old_format(grid_frame(("surf",)).head(3)).to_csv(tmp_path / "measurements.csv", index=False)

    with pytest.raises(ValueError, match="older dcsim-bench.*again"):
        load(tmp_path)


def test_load_refuses_a_directory_that_holds_only_older_row_files_in_plain_words(tmp_path):
    (tmp_path / "rows").mkdir()
    old = old_format(pd.DataFrame([row(hosts=64)]))
    old.to_csv(tmp_path / "rows" / "surf-h64-i5m-all-s1.0-default-measure-1.csv", index=False)

    with pytest.raises(ValueError, match="older dcsim-bench.*again"):
        load(tmp_path)


def test_load_reads_names_as_text_whatever_they_spell(tmp_path):
    named = row("2013", allocation_policy="null", failure_model="None", checkpoint_model="NA")
    write_csv(pd.DataFrame([named]), tmp_path / "measurements.csv")

    loaded = load(tmp_path).measurements.iloc[0]

    assert loaded["trace"] == "2013" and loaded["point"] == named["point"]
    assert (loaded["allocation_policy"], loaded["failure_model"], loaded["checkpoint_model"]) == ("null", "None", "NA")


def test_load_reads_a_blank_cell_as_a_missing_number(tmp_path):
    out_of_memory = row(heap_mb=256, exit_reason="OOM", simulate_s=math.nan)
    write_csv(pd.DataFrame([row(), out_of_memory]), tmp_path / "measurements.csv")

    simulated = load(tmp_path).measurements["simulate_s"]

    assert simulated.iloc[0] == 4.0 and math.isnan(simulated.iloc[1])


def test_load_reads_the_reference_flag_as_a_boolean(tmp_path):
    write_rows(pd.DataFrame([row(), row(hosts=64), row(heap_mb=1024)]), tmp_path)

    measurements = load(tmp_path).measurements

    assert measurements["reference"].dtype == bool
    assert sorted(measurements.loc[measurements["reference"], "heap_mb"]) == [1024, 4096]


def test_load_reads_per_point_files_by_stem(tmp_path):
    write_csv(grid_frame(), tmp_path / "measurements.csv")
    (tmp_path / "timeline").mkdir()
    pd.DataFrame({"t_s": [0.0, 1.0], "kind": ["rss", "heap_after_gc"], "mb": [100.0, 80.0]}).to_csv(
        tmp_path / "timeline" / "surf-h16-1.csv", index=False
    )

    dataset = load(tmp_path)

    assert set(dataset.timelines) == {"surf-h16-1"}
    assert dataset.cpu == {}
    assert "cores" in dataset.measurements.columns
