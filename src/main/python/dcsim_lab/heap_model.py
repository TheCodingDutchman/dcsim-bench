from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass

import numpy as np
import pandas as pd
from scipy.optimize import nnls

MIB = 1024 * 1024
MILLION = 1e6
THOUSAND = 1e3

SLOTS_OF_A_NEW_BUFFER = 8

ARRAY_HEADER_BYTES = 16
ELEMENT_BYTES_OF_THE_CPU_ARRAYS = (8, 8)
ELEMENT_BYTES_OF_THE_GPU_ARRAYS = (8, 4)

G1_REGIONS_MIB = (1, 2, 4, 8, 16, 32)
G1_REGIONS_OF_A_HEAP = 2048
SHARE_OF_A_REGION_THAT_TAKES_WHOLE_REGIONS = 0.5

HEAP_NAMES = ["base", "arrays", "task", "builder", "alive", "running", "hosts"]
MOST_ROUNDS_OF_ASSIGNING_PHASES = 50
WITHIN = 1.1


@dataclass(frozen=True)
class TwoPhaseHeap:
    rounded: bool = True
    added: bool = False
    target: str = "need_mb"

    def names(self) -> list[str]:
        return HEAP_NAMES

    def fit(self, frame: pd.DataFrame) -> np.ndarray:
        need = frame[self.target].to_numpy(dtype=float)
        kept, buffers = self.arrays(frame, [region_mib(value) for value in need])

        standard = frame["standard"].to_numpy()
        tasks, alive = frame["T"].to_numpy(dtype=float), frame["A"].to_numpy(dtype=float)
        running, hosts = frame["Run"].to_numpy(dtype=float), frame["H"].to_numpy(dtype=float)
        ones = np.ones(len(frame))

        if self.added:
            loaded = np.where(standard, buffers, 0.0)
            built = np.where(standard, tasks, 0.0)
            return relative_fit(np.column_stack([ones, kept + loaded, tasks, built, alive, running, hosts]), need)

        loading = standard & (alive < tasks / 2)
        weights = np.zeros(len(HEAP_NAMES))

        for round in range(MOST_ROUNDS_OF_ASSIGNING_PHASES):
            matrix = np.column_stack(
                [
                    ones,
                    kept + np.where(loading, buffers, 0.0),
                    tasks,
                    np.where(loading, tasks, 0.0),
                    np.where(loading, 0.0, alive),
                    np.where(loading, 0.0, running),
                    np.where(loading, 0.0, hosts),
                ]
            )
            weights = relative_fit(matrix, need)

            common, load, run = self.parts(frame, kept, buffers, weights)
            again = standard & (load >= run)
            if (again == loading).all():
                break
            loading = again

        return weights

    def predict(self, frame: pd.DataFrame, weights: np.ndarray) -> np.ndarray:
        if not self.rounded:
            return self.total(frame, None, weights)

        prediction = np.full(len(frame), np.nan)
        for region in G1_REGIONS_MIB:
            smallest, largest = region == G1_REGIONS_MIB[0], region == G1_REGIONS_MIB[-1]
            heap_below_this_region = 0 if smallest else G1_REGIONS_OF_A_HEAP * region // 2
            largest_heap_of_this_region = np.inf if largest else G1_REGIONS_OF_A_HEAP * region

            need = self.total(frame, region, weights)
            settled_here = np.isnan(prediction) & (need <= largest_heap_of_this_region)
            prediction[settled_here] = np.maximum(need[settled_here], heap_below_this_region + 1)

        return prediction

    def total(self, frame: pd.DataFrame, region: int | None, weights: np.ndarray) -> np.ndarray:
        kept, buffers = self.arrays(frame, [region] * len(frame))
        common, load, run = self.parts(frame, kept, buffers, weights)

        return common + (load + run if self.added else np.maximum(load, run))

    def arrays(self, frame: pd.DataFrame, regions: list) -> tuple[np.ndarray, np.ndarray]:
        tags = [f"r{region}" if self.rounded and region is not None else "plain" for region in regions]
        rows = list(frame.to_dict("records"))

        kept = np.array([row[f"kept_{tag}"] for row, tag in zip(rows, tags)], dtype=float)
        buffers = np.array([row[f"buffer_{tag}"] for row, tag in zip(rows, tags)], dtype=float)

        return kept, buffers

    @staticmethod
    def parts(frame: pd.DataFrame, kept: np.ndarray, buffers: np.ndarray, weights: np.ndarray):
        base, arrays, task, builder, alive, running, hosts = weights
        tasks = frame["T"].to_numpy(dtype=float)

        common = base + arrays * kept + task * tasks
        load = np.where(frame["standard"].to_numpy(), arrays * buffers + builder * tasks, 0.0)
        run = (
            alive * frame["A"].to_numpy(dtype=float)
            + running * frame["Run"].to_numpy(dtype=float)
            + hosts * frame["H"].to_numpy(dtype=float)
        )

        return common, load, run


@dataclass(frozen=True)
class Sum:
    target: str
    terms: tuple[str, ...]

    def names(self) -> list[str]:
        return list(self.terms)

    def fit(self, frame: pd.DataFrame) -> np.ndarray:
        return relative_fit(self.design(frame), frame[self.target].to_numpy(dtype=float))

    def predict(self, frame: pd.DataFrame, weights: np.ndarray) -> np.ndarray:
        return self.design(frame) @ weights

    def design(self, frame: pd.DataFrame) -> np.ndarray:
        columns = [np.ones(len(frame)) if term == "1" else frame[term].to_numpy(dtype=float) for term in self.terms]
        return np.column_stack(columns)


BASELINE = Sum("need_mb", ("1", "F_std", "F_eff", "F_gpu_std", "F_gpu_eff", "T_std", "T_eff", "T_gpu"))
CHOSEN = "JVM arrays optimizations considered"

VARIANTS = {
    "a cost per fragment and per task": BASELINE,
    "+ buffer slots": Sum("need_mb", (*BASELINE.terms, "K_std")),
    "+ tasks alive and running": Sum("need_mb", (*BASELINE.terms, "K_std", "A", "Run")),
    "+ hosts": Sum("need_mb", (*BASELINE.terms, "K_std", "A", "Run", "H")),
    "the same as two phases, added up": TwoPhaseHeap(rounded=False, added=True),
    "the larger of the two phases": TwoPhaseHeap(rounded=False),
    CHOSEN: TwoPhaseHeap(rounded=True),
}


def relative_fit(matrix: np.ndarray, target: np.ndarray) -> np.ndarray:
    weights, residual = nnls(matrix / target[:, None], np.ones(len(target)))
    return weights


def left_out(frame: pd.DataFrame, fit: Callable, predict: Callable) -> np.ndarray:
    predictions = pd.Series(np.nan, index=frame.index)

    for family in frame["family"].unique():
        inside = frame["family"] == family
        predictions[inside] = predict(frame[inside], fit(frame[~inside]))

    return predictions.to_numpy()


def spread(ratios) -> dict:
    ratios = pd.Series(np.asarray(ratios, dtype=float)).dropna()

    return {
        "rows": len(ratios),
        "lowest": ratios.min(),
        "highest": ratios.max(),
        "typical factor": typical_factor(ratios),
        "within 10%": (np.abs(np.log2(ratios)) <= np.log2(WITHIN)).mean(),
    }


def typical_factor(ratios) -> float:
    return float(2 ** np.abs(np.log2(np.asarray(ratios, dtype=float))).mean())


def task_costs(weights: np.ndarray) -> pd.DataFrame:
    base, arrays, task, builder, alive, running, hosts = weights
    per_task = MIB / MILLION

    kept_arrays = arrays * (2 * ARRAY_HEADER_BYTES + 16)
    buffers = arrays * (4 * ARRAY_HEADER_BYTES + 28 * SLOTS_OF_A_NEW_BUFFER)

    return pd.DataFrame(
        [
            {"state": "loaded, either loader", "bytes": task * per_task + kept_arrays},
            {"state": "being loaded by the standard loader, on top", "bytes": builder * per_task + buffers},
            {"state": "alive: submitted and not finished, on top", "bytes": alive * per_task},
            {"state": "running on a host, on top", "bytes": running * per_task},
        ]
    )


def terms(frame: pd.DataFrame) -> pd.DataFrame:
    standard = ~frame["efficient"].astype(bool)
    gpu = frame["gpu"].astype(bool)
    fragments = frame["fragments"] / MILLION
    tasks = frame["tasks"] / MILLION
    buffer_slots = frame["slots"] / MILLION

    described = frame.assign(
        standard=standard,
        F=fragments,
        T=tasks,
        K=buffer_slots,
        F_std=fragments.where(standard, 0.0),
        F_eff=fragments.where(~standard, 0.0),
        F_gpu_std=fragments.where(gpu & standard, 0.0),
        F_gpu_eff=fragments.where(gpu & ~standard, 0.0),
        T_std=tasks.where(standard, 0.0),
        T_eff=tasks.where(~standard, 0.0),
        T_gpu=tasks.where(gpu, 0.0),
        K_std=buffer_slots.where(standard, 0.0),
        A=frame["peak_alive"] / MILLION,
        Run=frame["peak_active"] / MILLION,
        H=frame["hosts"] / THOUSAND,
    )

    return array_columns(described)


def array_columns(frame: pd.DataFrame) -> pd.DataFrame:
    columns = {}

    for region in (None, *G1_REGIONS_MIB):
        tag = "plain" if region is None else f"r{region}"
        sizes = [array_mib(row.per_task, row.per_task_counts, bool(row.gpu), region) for row in frame.itertuples()]
        columns[f"kept_{tag}"] = [kept for kept, buffers in sizes]
        columns[f"buffer_{tag}"] = [buffers for kept, buffers in sizes]

    return frame.assign(**columns)


def array_mib(per_task: np.ndarray, counts: np.ndarray, gpu: bool, region: int | None) -> tuple[float, float]:
    kept_elements = ELEMENT_BYTES_OF_THE_CPU_ARRAYS + (ELEMENT_BYTES_OF_THE_GPU_ARRAYS if gpu else ())
    buffer_elements = ELEMENT_BYTES_OF_THE_CPU_ARRAYS + ELEMENT_BYTES_OF_THE_GPU_ARRAYS

    kept = sum(array_bytes(per_task, element, region) for element in kept_elements)
    buffers = sum(array_bytes(slots(per_task), element, region) for element in buffer_elements)

    gpu_arrays_of_a_task = sum(array_bytes(per_task, element, region) for element in ELEMENT_BYTES_OF_THE_GPU_ARRAYS)
    dropped_once_a_task_is_read = 0.0 if gpu else gpu_arrays_of_a_task.max()

    return float((kept * counts).sum() + dropped_once_a_task_is_read) / MIB, float((buffers * counts).sum()) / MIB


def array_bytes(lengths: np.ndarray, element: int, region: int | None) -> np.ndarray:
    size = (ARRAY_HEADER_BYTES + element * np.asarray(lengths, dtype=np.int64)).astype(np.float64)
    if region is None:
        return size

    region_bytes = region * MIB
    in_whole_regions = np.ceil(size / region_bytes) * region_bytes
    takes_whole_regions = size >= SHARE_OF_A_REGION_THAT_TAKES_WHOLE_REGIONS * region_bytes

    return np.where(takes_whole_regions, in_whole_regions, size)


def slots(fragments: np.ndarray) -> np.ndarray:
    fragments = np.asarray(fragments, dtype=np.int64)
    capacity = np.full(fragments.shape, SLOTS_OF_A_NEW_BUFFER, dtype=np.int64)

    while (capacity < fragments).any():
        grown_by_half = capacity + capacity // 2
        capacity = np.where(capacity < fragments, grown_by_half, capacity)

    return capacity


def region_mib(heap_mib: float) -> int:
    size = G1_REGIONS_MIB[0]
    while size * G1_REGIONS_OF_A_HEAP < heap_mib and size < G1_REGIONS_MIB[-1]:
        size *= 2

    return size
