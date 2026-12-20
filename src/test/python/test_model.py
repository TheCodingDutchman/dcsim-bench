import numpy as np
import pandas as pd
import pytest
from made_up import CURRENT_MODEL_OVER_NEED, WEIGHTS

from dcsim_lab import heap_model, replays
from dcsim_lab.heap_model import CHOSEN, Sum, left_out, spread
from dcsim_lab.results import Store
from dcsim_lab.study import CURRENT, FITTED, HeapStudy, generated

MIB = 1024 * 1024


def test_a_buffer_starts_at_eight_slots_and_grows_by_half():
    fragments = [1, 8, 9, 12, 13, 1021, 1022, 1531, 1532]

    assert list(heap_model.slots(np.array(fragments))) == [8, 8, 12, 12, 18, 1021, 1531, 1531, 2296]


@pytest.mark.parametrize(("heap", "region"), [(64, 1), (2048, 1), (2049, 2), (4097, 4), (16384, 8), (200_000, 32)])
def test_the_region_of_g1_follows_the_heap(heap, region):
    assert heap_model.region_mib(heap) == region


def test_an_array_of_half_a_region_or_more_takes_whole_regions():
    just_below, half, more_than_one = (MIB // 2 - 24) // 8, (MIB // 2) // 8, (MIB + 8) // 8

    sizes = heap_model.array_bytes(np.array([just_below, half, more_than_one]), 8, region=1)

    assert list(sizes) == [MIB // 2 - 8, MIB, 2 * MIB]
    assert list(heap_model.array_bytes(np.array([half]), 8, region=None)) == [16 + MIB // 2]


def test_the_standard_loader_buffers_the_gpu_columns_of_a_trace_without_them():
    per_task, counts = np.array([100]), np.array([1000])

    kept, buffers = heap_model.array_mib(per_task, counts, gpu=False, region=None)
    kept_gpu, buffers_gpu = heap_model.array_mib(per_task, counts, gpu=True, region=None)

    assert buffers == buffers_gpu
    assert kept_gpu > kept > 2 * 1000 * 100 * 8 / MIB


def test_a_generated_trace_spreads_its_fragments_evenly_and_the_first_tasks_get_one_more():
    workloads = pd.DataFrame(
        [
            {"trace": "a", "loader": "trace", "tasks": 3, "fragments": 10, "task_minutes": 60, "tasks_at_once": 1000}
            | {"cores": 1, "steady": False, "staggered": False, "gpu": False},
        ]
    )

    trace = generated(workloads).iloc[0]

    assert list(trace["per_task"]) == [3, 4] and list(trace["per_task_counts"]) == [2, 1]
    assert trace["slots"] == 24 and not trace["efficient"]


def test_a_sum_is_fitted_on_the_relative_error_with_weights_at_zero_or_above():
    frame = pd.DataFrame({"a": [1.0, 2.0, 3.0, 4.0], "b": [4.0, 1.0, 3.0, 2.0]})
    frame["target"] = 10 + 3 * frame["a"]
    model = Sum("target", ("1", "a", "b"))

    weights = model.fit(frame)

    assert weights == pytest.approx([10, 3, 0], abs=1e-9)
    assert model.predict(frame, weights) == pytest.approx(frame["target"])


def test_a_row_is_predicted_by_a_fit_without_its_family():
    frame = pd.DataFrame({"family": ["a", "a", "b", "c"], "x": [1.0, 2.0, 3.0, 4.0], "target": [2.0, 4.0, 6.0, 80.0]})
    model = Sum("target", ("x",))

    unseen = left_out(frame, model.fit, model.predict)

    assert unseen[3] == pytest.approx(8.0), "the fit that has not seen family c knows nothing of its 80"
    assert unseen[0] > 2.0, "the fit without family a leans towards c"


def test_the_spread_of_ratios_is_their_range_and_their_typical_factor():
    described = spread([0.5, 1.0, 2.0, 1.05])

    assert (described["lowest"], described["highest"]) == (0.5, 2.0)
    assert described["typical factor"] == pytest.approx(2 ** ((1 + 0 + 1 + np.log2(1.05)) / 4))
    assert described["within 10%"] == 0.5


def test_the_fit_of_two_phases_finds_the_weights_that_made_the_needs(study):
    assert study.weights == pytest.approx(WEIGHTS, rel=0.05)


def test_the_chosen_formula_is_the_best_of_its_variants_on_families_it_has_not_seen(study):
    unseen = study.shaped.summary.set_index("model")["unseen: typical factor"]

    assert unseen.idxmin() == CHOSEN
    assert unseen[CHOSEN] < 1.02 < unseen["a cost per fragment and per task"]


def test_a_search_is_fitted_once_and_never_with_tables(study):
    rows = study.rows

    assert not rows.duplicated(["family", "efficient", "hosts"]).any()
    assert set(rows["tables"]) == {"NONE"} and len(rows) < len(study.needs)


def test_a_task_costs_more_in_each_state():
    costs = heap_model.task_costs(WEIGHTS)["bytes"]

    assert costs[0] == pytest.approx(270 * MIB / 1e6 + 48) and costs[3] == pytest.approx(1450 * MIB / 1e6)


def test_the_test_on_the_real_traces_predicts_what_the_fit_has_not_seen(study):
    test = study.test

    assert len(test) == 18
    assert (test[FITTED] / test["need_mb"]).between(0.95, 1.05).all()
    assert (test[CURRENT] / test["need_mb"]).round(6).eq(CURRENT_MODEL_OVER_NEED).all()


def test_a_real_trace_that_is_neither_described_nor_there_is_refused_in_plain_words(tmp_path):
    study = HeapStudy(Store(tmp_path / "results"), tmp_path / "elsewhere")

    with pytest.raises(ValueError, match="traces/surf.*elsewhere.*--traces.*trace-features.csv"):
        study.trace_features(["traces/surf"])


def service_table() -> pd.DataFrame:
    return pd.DataFrame(
        {
            "timestamp": [300_000, 600_000, 900_000],
            "tasks_total": [10, 10, 10],
            "tasks_completed": [0, 4, 9],
            "tasks_terminated": [0, 0, 1],
            "attempts_failure": [0, 1, 1],
            "tasks_pending": [6, 2, 0],
            "tasks_active": [4, 4, 0],
        }
    )


def test_a_replay_counts_what_its_service_table_holds():
    counted = replays.simulated(service_table())

    assert counted["peak_alive"] == 10 and counted["peak_active"] == 4 and counted["peak_pending"] == 6
    assert counted["tasks_completed"] == 9 and counted["tasks_terminated"] == 1
    assert counted["simulated_h"] == pytest.approx(600 / 3600)
    assert counted["running_task_hours"] == pytest.approx((4 * 300 + 4 * 300 + 2 * 300) / 3600)


def replayed(**changes) -> pd.DataFrame:
    scenario = {"files": "a", "loader": "efficient-trace", "hosts": 8, "failure": "nofail", "checkpoints": "nockpt", "seed": 0, "exit": 0}

    return pd.DataFrame([scenario | replays.simulated(service_table()) | changes])


def measured(trace: str) -> pd.DataFrame:
    return pd.DataFrame([{"trace": trace, "hosts": 8, "failure_model": "nofail", "checkpoint_model": "nockpt", "seed": 0}])


def test_both_loaders_of_a_trace_take_the_counts_of_its_one_replay():
    assert replays.with_replay(measured("a"), replayed())["peak_alive"].item() == 10
    assert replays.with_replay(measured("a-eff"), replayed())["peak_alive"].item() == 10
    assert replays.with_replay(measured("marconi"), replayed(files="marconi_efficient"))["peak_alive"].item() == 10


def test_a_scenario_without_a_finished_replay_is_refused():
    with pytest.raises(ValueError, match="1 of 1 measured scenarios have no finished replay"):
        replays.with_replay(measured("a"), replayed(exit=3))
