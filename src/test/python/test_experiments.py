import json

import pytest
from conftest import ROOT

from dcsim_lab import experiments
from dcsim_lab.experiments import FindMinMemory, Measure, Part
from dcsim_lab.grid import Checkpoint, FailureModel, Grid, Tables, Workload

PARTS = {
    "model-shape": [
        "heap-sweep",
        "min-memory",
        "syn-shape",
        "syn-shape-replay",
        "syn-loader",
        "syn-loader-replay",
        "syn-live",
        "syn-live-replay",
        "syn-export-memory",
        "syn-export-memory-replay",
    ],
    "model-evaluation": ["syn-test-min-memory", "syn-test-min-memory-replay"],
    "dispatcher": ["web-dispatch-large", "syn-test-failures"],
}

POINTS = {
    "heap-sweep": 2520,
    "min-memory": 666,
    "syn-shape": 48,
    "syn-shape-replay": 24,
    "syn-loader": 20,
    "syn-loader-replay": 10,
    "syn-live": 26,
    "syn-live-replay": 13,
    "syn-export-memory": 8,
    "syn-export-memory-replay": 4,
    "syn-test-min-memory": 18,
    "syn-test-min-memory-replay": 15,
    "web-dispatch-large": 2400,
    "syn-test-failures": 540,
}

ORIGINALS = {
    "heap-sweep": "traces/heap-sweep.json",
    "min-memory": "traces/min-memory.json",
    "syn-shape": "brainstorming/synthetic-experiment/grids/shape.json",
    "syn-loader": "brainstorming/synthetic-experiment/grids/loader.json",
    "syn-live": "brainstorming/synthetic-experiment/grids/live.json",
    "syn-export-memory": "brainstorming/synthetic-experiment/grids/export-memory.json",
    "syn-test-min-memory": "brainstorming/synthetic-experiment/grids/test-min-memory.json",
    "web-dispatch-large": "brainstorming/web-dispatch/grid-large.json",
    "syn-test-failures": "brainstorming/synthetic-experiment/grids/test-failures.json",
}

EVERY_PART = [part for experiment in experiments.ALL for part in experiment.parts]
REPLAYS = [part for part in EVERY_PART if part.name.endswith("-replay")]


def planned(part, bench, tmp_path):
    missing = [trace for trace in part.grid.stored_traces() if not (ROOT / trace).is_dir()]
    if missing:
        pytest.skip(f"{missing[0]} is not part of the repository")

    return bench.plan(part.grid.write(tmp_path / "grid.json"), ROOT)


def test_the_three_experiments_have_the_parts_that_their_figures_read():
    assert {experiment.name: [part.name for part in experiment.parts] for experiment in experiments.ALL} == PARTS


def test_every_part_has_a_count_of_points_to_check():
    assert [part.name for part in EVERY_PART] == list(POINTS)


@pytest.mark.parametrize("name", ORIGINALS)
def test_a_part_writes_the_grid_file_it_was_first_run_from(name):
    original = ROOT / ORIGINALS[name]
    if not original.exists():
        pytest.skip(f"{original} is not part of the repository")

    [part] = experiments.parts_named(name)
    assert part.grid.to_json() == json.loads(original.read_text())


@pytest.mark.parametrize("part", EVERY_PART, ids=lambda part: part.name)
def test_dcsim_bench_accepts_the_grid_and_lists_the_points_it_was_designed_with(part, bench, tmp_path):
    plan = planned(part, bench, tmp_path)

    assert len(plan.points) == POINTS[part.name]
    assert plan.repeats == (part.grid.repeats or 1)


@pytest.mark.parametrize("replay", REPLAYS, ids=lambda part: part.name)
def test_a_replay_simulates_each_scenario_once_with_the_efficient_loader_and_the_service_table_alone(replay, bench, tmp_path):
    plan = planned(replay, bench, tmp_path)

    assert all("-service_only-" in point for point in plan.points)
    assert replay.grid.tables == [Tables.SERVICE_ONLY] and replay.command == Measure(keep_output=True)


def test_a_replay_keeps_the_scenarios_of_the_part_that_it_replays():
    measured = Part(
        "failing",
        "A test.",
        Grid(
            workloads=[Workload.synthetic("failing", hosts=[8], tasks=[10])],
            failure_models=[FailureModel.none(), FailureModel.prefab("G5k06Exp")],
            checkpoint_models=[Checkpoint.none(), Checkpoint.every("1 hours", "5 minutes", name="hourly")],
            seeds=[0, 1, 2],
            max_heap_mb=[1024],
        ),
    )

    replay = measured.replay()

    assert replay.name == "failing-replay"
    assert replay.grid.failure_models == measured.grid.failure_models and replay.grid.seeds == measured.grid.seeds
    assert replay.grid.checkpoint_models == measured.grid.checkpoint_models


def test_a_replay_of_stored_traces_leaves_out_the_trace_whose_efficient_twin_it_has():
    [replay] = experiments.parts_named("syn-test-min-memory-replay")
    stored = [workload.name for workload in replay.grid.workloads]

    assert "marconi" not in stored and "marconi_efficient" in stored
    assert "solvinity" not in stored and "solvinity_efficient" in stored
    assert "surf" in stored


def test_a_search_grid_has_one_heap_so_that_each_search_is_one_point():
    searches = [part for part in EVERY_PART if isinstance(part.command, FindMinMemory)]

    assert len(searches) == 6 and all(len(part.grid.max_heap_mb) == 1 for part in searches)


def test_a_name_is_an_experiment_with_all_its_parts_or_one_part():
    assert [part.name for part in experiments.parts_named("model-evaluation")] == PARTS["model-evaluation"]
    assert [part.name for part in experiments.parts_named("min-memory")] == ["min-memory"]


def test_an_unknown_name_is_refused_with_the_experiments_and_the_parts_that_exist():
    with pytest.raises(ValueError, match="no experiment and no part 'heap'.*model-shape.*Their parts are: heap-sweep"):
        experiments.parts_named("heap")

    with pytest.raises(ValueError, match="no experiment 'heap-sweep'.*model-shape, model-evaluation, dispatcher"):
        experiments.named("heap-sweep")


def test_a_measured_point_is_finished_when_every_repeat_has_its_row():
    rows = {"surf-h16-x1024m-1", "surf-h16-x1024m-2", "borg-h200-x1024m-1"}

    finished = Measure().finished(["surf-h16-x1024m", "borg-h200-x1024m"], 2, rows)

    assert finished == {"surf-h16-x1024m"}


def test_a_search_is_finished_when_a_row_of_its_point_exists_under_any_heap():
    rows = {"surf-h16-x280m-1", "surf-h16-x140m-1", "surf-h64-x300m-2"}

    finished = FindMinMemory().finished(["surf-h16-x48000m", "surf-h64-x48000m", "borg-h200-x48000m"], 1, rows)

    assert finished == {"surf-h16-x48000m"}, "the second search has a row of another repeat only"
