import math

import pandas as pd
import pytest
from factory import REFERENCE, grid_frame, old_format, row, write_csv, write_dispatch, write_rows

from dcsim_lab.results import SETTINGS, Store, need_of_each_search, on_reference_hosts, read_measurements, reference_points


def test_the_reference_point_is_the_flagged_run_under_the_largest_heap():
    frame = grid_frame()

    reference = reference_points(frame).set_index("trace")

    assert sorted(reference.index) == ["borg", "surf"]
    for setting in SETTINGS:
        assert set(reference[setting]) == {REFERENCE[setting]}


def test_an_unflagged_run_under_a_larger_heap_is_not_the_reference_point():
    frame = pd.DataFrame([row(heap_mb=256), row(heap_mb=1024), row(hosts=64, heap_mb=8192)])

    reference = reference_points(frame)

    assert reference["heap_mb"].item() == 1024 and reference["hosts"].item() == 16


def test_a_trace_without_a_flagged_run_has_no_reference_point():
    frame = pd.DataFrame([row(), row(hosts=64), row("borg", hosts=64), row("borg", hosts=256)])

    assert list(reference_points(frame)["trace"]) == ["surf"]


def test_the_runs_on_the_reference_hosts_are_those_on_the_first_number_of_hosts_of_each_trace():
    borg = [row("borg", hosts=64, reference=True), row("borg", hosts=64, tables="NONE"), row("borg", tables="NONE")]
    frame = pd.DataFrame([row(), row(tables="NONE"), row(hosts=64), *borg])

    kept = on_reference_hosts(frame)

    assert kept.groupby("trace")["hosts"].unique().map(list).to_dict() == {"borg": [64], "surf": [16]}
    assert len(kept) == 4, "whatever the other settings of a run are"


def test_the_need_of_a_search_is_the_smallest_heap_under_which_a_run_finished():
    endings = {280: "OK", 140: "OOM", 210: "OK", 175: "OOM"}
    frame = pd.DataFrame([row(heap_mb=heap, exit_reason=ending) for heap, ending in endings.items()] + [row("borg", heap_mb=96)])

    need = need_of_each_search(frame).reset_index().set_index("trace")["need_mb"]

    assert need.to_dict() == {"borg": 96, "surf": 210}


def test_repeats_collapse_to_the_median_of_a_reference_point():
    frame = grid_frame(("surf",), repeats=2)

    reference = reference_points(frame)

    assert len(reference) == 1
    assert reference["wall_s"].item() == pytest.approx(5.25), "the median of 5.0 and 5.5"
    assert reference["repeat"].item() == 1


def test_flagged_runs_of_grids_with_different_first_values_are_refused():
    frame = pd.DataFrame([row(), row(hosts=64, reference=True), row("borg")])

    with pytest.raises(ValueError, match="surf.*hosts.*directory"):
        reference_points(frame)


def test_read_measurements_prefers_the_row_files_over_a_stale_merged_csv(tmp_path):
    frame = grid_frame(("surf",)).head(6)
    write_rows(frame, tmp_path)
    write_csv(frame.head(2), tmp_path / "measurements.csv")

    measurements = read_measurements(tmp_path)

    assert len(measurements) == len(frame)


@pytest.mark.parametrize("missing", ["reference", *[setting for setting in SETTINGS if setting != "seed"]])
def test_read_measurements_skips_a_row_file_that_lacks_a_column_of_the_grid(missing, tmp_path):
    write_rows(pd.DataFrame([row(), row(tables="NONE")]), tmp_path)
    pd.DataFrame([row(hosts=64)]).drop(columns=missing).to_csv(tmp_path / "rows" / "incomplete-1.csv", index=False)

    measurements = read_measurements(tmp_path)

    assert list(measurements["hosts"]) == [16, 16]


def test_a_run_from_before_the_seed_axis_ran_from_seed_zero(tmp_path):
    write_rows(pd.DataFrame([row(), row(tables="NONE")]).drop(columns="seed"), tmp_path)

    measurements = read_measurements(tmp_path)

    assert list(measurements["seed"]) == [0, 0]


def test_read_measurements_skips_the_row_files_of_an_older_dcsim_bench(tmp_path):
    write_rows(pd.DataFrame([row(), row(tables="NONE")]), tmp_path)
    old = old_format(pd.DataFrame([row(hosts=64)]))
    old.to_csv(tmp_path / "rows" / "surf-h64-i5m-all-s1.0-default-measure-1.csv", index=False)

    measurements = read_measurements(tmp_path)

    assert list(measurements["hosts"]) == [16, 16]


def test_read_measurements_reads_the_merged_csv_when_no_row_file_is_current(tmp_path):
    (tmp_path / "rows").mkdir()
    old = old_format(pd.DataFrame([row(hosts=64)]))
    old.to_csv(tmp_path / "rows" / "surf-h64-i5m-all-s1.0-default-measure-1.csv", index=False)
    write_csv(pd.DataFrame([row(), row(tables="NONE")]), tmp_path / "measurements.csv")

    measurements = read_measurements(tmp_path)

    assert list(measurements["hosts"]) == [16, 16]


def test_read_measurements_refuses_the_merged_csv_of_an_older_dcsim_bench_in_plain_words(tmp_path):
    old_format(grid_frame(("surf",)).head(3)).to_csv(tmp_path / "measurements.csv", index=False)

    with pytest.raises(ValueError, match="older dcsim-bench.*again"):
        read_measurements(tmp_path)


def test_read_measurements_refuses_a_directory_that_holds_only_older_row_files_in_plain_words(tmp_path):
    (tmp_path / "rows").mkdir()
    old = old_format(pd.DataFrame([row(hosts=64)]))
    old.to_csv(tmp_path / "rows" / "surf-h64-i5m-all-s1.0-default-measure-1.csv", index=False)

    with pytest.raises(ValueError, match="older dcsim-bench.*again"):
        read_measurements(tmp_path)


def test_read_measurements_reads_names_as_text_whatever_they_spell(tmp_path):
    named = row("2013", allocation_policy="null", failure_model="None", checkpoint_model="NA")
    write_csv(pd.DataFrame([named]), tmp_path / "measurements.csv")

    loaded = read_measurements(tmp_path).iloc[0]

    assert loaded["trace"] == "2013" and loaded["point"] == named["point"]
    assert (loaded["allocation_policy"], loaded["failure_model"], loaded["checkpoint_model"]) == ("null", "None", "NA")


def test_read_measurements_reads_a_blank_cell_as_a_missing_number(tmp_path):
    out_of_memory = row(heap_mb=256, exit_reason="OOM", simulate_s=math.nan)
    write_csv(pd.DataFrame([row(), out_of_memory]), tmp_path / "measurements.csv")

    simulated = read_measurements(tmp_path)["simulate_s"]

    assert simulated.iloc[0] == 4.0 and math.isnan(simulated.iloc[1])


def test_read_measurements_reads_the_reference_flag_as_a_boolean(tmp_path):
    write_rows(pd.DataFrame([row(), row(hosts=64), row(heap_mb=1024)]), tmp_path)

    measurements = read_measurements(tmp_path)

    assert measurements["reference"].dtype == bool
    assert sorted(measurements.loc[measurements["reference"], "heap_mb"]) == [1024, 4096]


def test_a_replay_has_as_many_results_as_it_counted_scenarios(tmp_path):
    store = Store(tmp_path)
    store.directory("syn-shape-replay").mkdir()
    (store.directory("syn-shape-replay") / "replays.csv").write_text("files,hosts,peak_alive\nshape,63,100\nsingle,63,30000\n")

    assert store.runs("syn-shape-replay") == 2 and store.has("syn-shape-replay")
    assert not store.has("syn-shape")


def test_a_dispatch_counts_a_run_once_however_many_attempts_it_took(tmp_path):
    store = Store(tmp_path)
    write_dispatch(store.directory("sent"))

    assert store.was_dispatched("sent") and store.runs("sent") == 4


def test_a_dispatch_is_read_with_its_moments_as_times_and_a_start_nobody_saw_as_missing(tmp_path):
    store = Store(tmp_path)
    write_dispatch(store.directory("sent"))

    executions = store.dispatched("sent").executions.set_index("execution_id")

    waited = executions.loc["first", "started_at"] - executions.loc["first", "created_at"]
    assert waited == pd.Timedelta(seconds=30)
    assert pd.isna(executions.loc["again", "started_at"])


def test_a_dispatch_by_somebody_who_is_no_administrator_has_no_executions(tmp_path):
    store = Store(tmp_path)
    write_dispatch(store.directory("sent"), administrator=False)

    dispatched = store.dispatched("sent")

    assert dispatched.executions.empty and dispatched.capacity.empty and len(dispatched.attempts) == 6
