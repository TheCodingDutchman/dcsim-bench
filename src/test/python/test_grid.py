from dcsim_lab import Checkpoint, Collector, FailureModel, Grid, Policy, Tables, Workload


def small_grid(**axes) -> Grid:
    return Grid(workloads=[Workload.stored("surf", "traces/surf")], hosts=[16], max_heap_mb=[1024], **axes)


def test_a_grid_writes_the_keys_that_were_set_and_no_others():
    body = small_grid(tables=[Tables.NONE], point_timeout_minutes=10).to_json()

    assert body == {
        "workloads": [{"name": "surf", "path": "traces/surf"}],
        "hosts": [16],
        "maxHeapMb": [1024],
        "tables": ["NONE"],
        "pointTimeoutMinutes": 10,
    }, "an axis that is left out keeps the default of dcsim-bench, which Python does not repeat"


def test_the_keys_of_the_grid_file_are_in_camel_case():
    grid = small_grid(
        allocation_policies=[Policy.prefab("Mem", name="mem")],
        failure_models=[FailureModel.none(), FailureModel.prefab("G5k06Exp")],
        checkpoint_models=[Checkpoint.none(), Checkpoint.every("1 hours", "5 minutes", name="hourly")],
        export_interval_minutes=[5, 1],
        sample_fractions=[1.0],
        seeds=[0, 1],
        collectors=[Collector.SERIAL],
        repeats=2,
    )

    body = grid.to_json()

    assert body["allocationPolicies"] == [{"name": "mem", "spec": {"type": "prefab", "prefabName": "Mem"}}]
    assert body["failureModels"][1] == {"name": "G5k06Exp", "spec": {"type": "prefab", "prefabName": "G5k06Exp"}}
    assert body["checkpointModels"] == [
        {"name": "nockpt"},
        {"name": "hourly", "spec": {"interval": "1 hours", "duration": "5 minutes"}},
    ]
    assert body["exportIntervalMinutes"] == [5, 1] and body["sampleFractions"] == [1.0]
    assert body["collectors"] == ["SERIAL"] and body["repeats"] == 2


def test_a_synthetic_workload_lists_its_properties_under_the_key_synthetic():
    workload = Workload.synthetic("live", hosts=[7], tasks=[100], fragments_per_task=[1], tasks_at_once=[10, 100])

    assert workload.to_json() == {
        "name": "live",
        "hosts": [7],
        "synthetic": {"tasks": [100], "fragmentsPerTask": [1], "tasksAtOnce": [10, 100]},
    }


def test_a_grid_is_written_as_the_json_file_that_dcsim_bench_reads(bench, tmp_path):
    grid = Grid(
        workloads=[Workload.synthetic("mix", hosts=[64], tasks=[100, 10_000], fragments=[1_000_000], efficient=[False, True])],
        failure_models=[FailureModel.none(), FailureModel.prefab("G5k06Exp")],
        tables=[Tables.NONE],
        max_heap_mb=[1024, 256],
    )

    plan = bench.plan(grid.write(tmp_path / "deeper" / "grid.json"), tmp_path)

    assert len(plan.points) == 2 * 2 * 2 * 2


def test_a_grid_names_the_stored_traces_it_reads():
    grid = Grid(
        workloads=[Workload.stored("surf", "traces/surf"), Workload.synthetic("mix", tasks=[1], fragments=[1])],
        hosts=[1],
        max_heap_mb=[64],
    )

    assert grid.stored_traces() == ["traces/surf"]
