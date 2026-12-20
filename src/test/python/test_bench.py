import json

import pandas as pd
import pytest
import stub
from factory import old_format, row

from dcsim_lab import Grid, Part, Workload
from dcsim_lab.bench import Bench, BenchError, Plan

PLAN = """bitbrains-small: 50 tasks, 276979 fragments, 4559244 s of simulated time
surf-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m  heap 4096 MB  shipped model says 3 s and 103 MB
surf-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x1024m  heap 1024 MB  shipped model says 3 s and 103 MB
1 workload-host pairs x 2 maxHeapMb
2 points, 3 repeat(s) each
"""

POINTS = [f"tiny-t{tasks}-h8-x1024m" for tasks in (1, 2, 3, 4, 5)]
TINY = Part(
    "tiny",
    "A test.",
    Grid(workloads=[Workload.synthetic("tiny", hosts=[8], tasks=[1, 2, 3, 4, 5], fragments=[10])], max_heap_mb=[1024]),
)


@pytest.fixture
def stub_bench(tmp_path) -> Bench:
    return Bench.find(stub.install(tmp_path / "bench", POINTS))


def test_a_plan_lists_the_points_in_order_and_the_repeats():
    plan = Plan.parse(PLAN)

    assert plan.points == (
        "surf-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m",
        "surf-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x1024m",
    )
    assert plan.repeats == 3


def test_a_plan_whose_count_disagrees_with_its_points_is_refused():
    with pytest.raises(BenchError, match="could not be read"):
        Plan.parse(PLAN.replace("2 points", "5 points"))


def test_a_directory_without_the_tool_is_refused_in_plain_words(tmp_path):
    with pytest.raises(BenchError, match="holds no dcsim-bench"):
        Bench.find(tmp_path)


def test_the_tool_is_found_where_the_variable_says(tmp_path, monkeypatch):
    home = stub.install(tmp_path / "elsewhere", POINTS)
    monkeypatch.setenv("DCSIM_BENCH_HOME", str(home))

    assert Bench.find().home == home


def test_what_the_tool_refuses_is_raised_with_its_own_words(bench, tmp_path):
    (tmp_path / "grid.json").write_text('{"workloads": [], "maxHeapMb": [64]}')

    with pytest.raises(BenchError, match="workloads: must not be empty"):
        bench.plan(tmp_path / "grid.json", tmp_path)


def test_a_run_writes_its_grid_and_the_properties_of_its_traces_beside_the_results(stub_bench, tmp_path):
    out = tmp_path / "results" / "out-tiny"

    code = stub_bench.run(TINY, tmp_path, out)

    assert code == 0
    assert json.loads((out / "grid.json").read_text()) == TINY.grid.to_json()
    assert (out / "workloads.csv").read_text().startswith("trace,generated,loader")
    assert len(list((out / "rows").glob("*.csv"))) == 5


def test_a_run_calls_the_command_of_the_part_with_the_grid_the_traces_the_output_and_the_flags(stub_bench, tmp_path):
    out = tmp_path / "out"

    stub_bench.run(TINY, tmp_path, out, ["--max-points", "2", "--histogram"])

    measure = stub.calls(stub_bench.home)[-1]
    assert measure[:7] == ["measure", "--grid", str(out / "grid.json"), "--traces", str(tmp_path), "--out", str(out)]
    assert measure[7:] == ["--max-points", "2", "--histogram"]
    assert len(list((out / "rows").glob("*.csv"))) == 2


def test_a_run_whose_traces_are_not_there_is_refused_with_the_words_of_the_tool_and_the_directory(bench, tmp_path):
    stored = Part("real", "A test.", Grid(workloads=[Workload.stored("surf", "traces/surf", hosts=[1])], max_heap_mb=[64]))

    with pytest.raises(BenchError, match=f"grid of real: trace 'surf' has no tasks table.*relative to {tmp_path}.*--traces"):
        bench.run(stored, tmp_path, tmp_path / "out")


def test_a_run_refuses_a_directory_that_holds_the_rows_of_an_older_dcsim_bench(stub_bench, tmp_path):
    out = tmp_path / "out"
    (out / "rows").mkdir(parents=True)
    old_format(pd.DataFrame([row()])).to_csv(out / "rows" / "surf-h16-1.csv", index=False)

    with pytest.raises(ValueError, match="older dcsim-bench.*--results"):
        stub_bench.run(TINY, tmp_path, out)

    assert not stub.calls(stub_bench.home)
