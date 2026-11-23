import pandas as pd
from factory import SEARCH_MINIMUM, grid_frame, row, search_frame

from dcsim_bench_plots.data import derive
from dcsim_bench_plots.search import runs_of_searches, searches


def test_a_search_is_replayed_to_the_minimum_it_logged():
    found = searches(derive(search_frame()))

    assert len(found) == 1
    search = found.iloc[0]
    assert search["start_mb"] == 280, "the search starts at the prediction, truncated as Kotlin's toInt() does"
    assert (search["failed_mb"], search["finished_mb"]) == (140, 175)
    assert search["minimum_mb"] == SEARCH_MINIMUM
    assert search["settled"]


def test_a_search_with_a_finer_tolerance_is_followed_to_its_end():
    steps = {280: "OK", 140: "OOM", 210: "OK", 175: "OK", 157: "OK", 148: "OOM", 152: "OK"}
    runs = [row(heap_mb=heap, exit_reason=ending, exit_code=0 if ending == "OK" else 3) for heap, ending in steps.items()]

    search = searches(derive(pd.DataFrame(runs))).iloc[0]

    assert (search["failed_mb"], search["finished_mb"]) == (148, 152)
    assert search["minimum_mb"] == 150
    assert search["settled"]


def test_each_trace_has_a_search_of_its_own():
    found = searches(derive(search_frame(("surf", "borg"))))

    assert sorted(found["trace"]) == ["borg", "surf"]
    assert set(found["minimum_mb"]) == {SEARCH_MINIMUM}


def test_a_search_that_timed_out_at_the_prediction_and_at_twice_it_gave_up():
    runs = [
        row(heap_mb=280, exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0),
        row(heap_mb=560, exit_reason="TIMEOUT", exit_code=137, wall_s=1800.0),
    ]

    found = searches(derive(pd.DataFrame(runs)))

    assert not found.iloc[0]["settled"]


def test_the_heap_axis_of_a_grid_is_not_a_search():
    found = searches(derive(grid_frame()))

    assert found.empty
    assert found["settled"].dtype == bool, "an empty result still masks rows, not columns"


def test_runs_that_miss_a_step_of_the_search_are_not_a_search():
    frame = search_frame()
    missing_a_step = frame[frame["heap_mb"] != 210]

    assert searches(derive(missing_a_step)).empty


def test_every_run_of_a_search_knows_its_heap_as_a_multiple_of_the_minimum():
    runs = runs_of_searches(derive(search_frame()))

    assert len(runs) == len(search_frame())
    start = runs[runs["heap_mb"] == 280].iloc[0]
    assert start["heap_vs_minimum"] == 280 / SEARCH_MINIMUM
