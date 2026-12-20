from __future__ import annotations

import math
from functools import cache
from itertools import product
from pathlib import Path

import pandas as pd

HEADER = (
    "point,repeat,reference,trace,tasks,fragments,span_s,hosts,allocation_policy,failure_model,checkpoint_model,"
    "export_interval_s,tables,sample_fraction,seed,loader,active_processors,collector,heap_mb,predicted_heap_mb,"
    "predicted_seconds,exit_code,exit_reason,wall_s,simulate_s,cpu_total_s,cpu_simulation_s,cpu_writer_s,cpu_gc_s,"
    "cpu_jit_s,cpu_other_s,rss_peak_mb,vm_hwm_mb,heap_peak_used_mb,heap_after_gc_peak_mb,gc_pause_s,gc_count,"
    "output_bytes,java_loading_share,java_simulating_share,java_exporting_share,java_other_share"
)

AXES = {
    "hosts": (16, 64),
    "allocation_policy": ("mem", "core-mem"),
    "failure_model": ("nofail", "g5k"),
    "checkpoint_model": ("nockpt", "hourly"),
    "export_interval_s": (300, 60),
    "tables": ("ALL", "NONE", "HOST_ONLY"),
    "sample_fraction": (1.0, 0.1),
    "seed": (0,),
    "collector": ("DEFAULT", "SERIAL", "G1"),
    "heap_mb": (4096, 1024, 256),
}

REFERENCE = {setting: values[0] for setting, values in AXES.items()}

MEASURED = {
    "repeat": 1,
    "tasks": 6295,
    "fragments": 2_323_475,
    "span_s": 604_800.0,
    "loader": "trace",
    "active_processors": 16,
    "predicted_heap_mb": 280.0,
    "predicted_seconds": 21.0,
    "exit_code": 0,
    "exit_reason": "OK",
    "wall_s": 5.0,
    "simulate_s": 4.0,
    "cpu_total_s": 12.0,
    "cpu_simulation_s": 5.0,
    "cpu_writer_s": 2.0,
    "cpu_gc_s": 2.0,
    "cpu_jit_s": 2.5,
    "cpu_other_s": 0.5,
    "rss_peak_mb": 600.0,
    "vm_hwm_mb": 610.0,
    "heap_peak_used_mb": 400.0,
    "heap_after_gc_peak_mb": 150.0,
    "gc_pause_s": 0.3,
    "gc_count": 12,
    "output_bytes": 9_000_000,
    "java_loading_share": 0.3,
    "java_simulating_share": 0.5,
    "java_exporting_share": 0.15,
    "java_other_share": 0.05,
}

SLOWDOWN = {
    "hosts": {64: 1.4},
    "allocation_policy": {"core-mem": 1.1},
    "failure_model": {"g5k": 1.2},
    "checkpoint_model": {"hourly": 1.3},
    "export_interval_s": {60: 1.8},
    "tables": {"NONE": 0.7, "HOST_ONLY": 0.8},
    "sample_fraction": {0.1: 0.3},
    "heap_mb": {1024: 1.2},
}

OUTPUT_BYTES = {"ALL": 9_000_000, "HOST_ONLY": 2_000_000, "NONE": 0}


def row(trace: str = "surf", **overrides) -> dict:
    values = {**REFERENCE, **MEASURED, "trace": trace, **overrides}

    values["point"] = (
        f"{trace}-h{values['hosts']}-{values['allocation_policy']}-{values['failure_model']}"
        f"-{values['checkpoint_model']}-i{values['export_interval_s'] // 60}m-{values['tables'].lower()}"
        f"-s{values['sample_fraction']}-seed{values['seed']}-{values['collector'].lower()}-x{values['heap_mb']}m"
    )
    on_first_values = all(values[setting] == first for setting, first in REFERENCE.items() if setting != "heap_mb")
    values.setdefault("reference", on_first_values)

    return {column: values[column] for column in HEADER.split(",")}


def measured(settings: dict, size: int, slower: float) -> dict:
    if settings["heap_mb"] == min(AXES["heap_mb"]):
        return {"exit_code": 3, "exit_reason": "OOM", "wall_s": 2.0 * size, "simulate_s": math.nan}

    slowdown = math.prod(SLOWDOWN.get(setting, {}).get(value, 1.0) for setting, value in settings.items())
    exports = REFERENCE["export_interval_s"] // settings["export_interval_s"]

    measurements = {
        "wall_s": 5.0 * size * slowdown * slower,
        "gc_pause_s": 0.3 * size * REFERENCE["heap_mb"] / settings["heap_mb"],
        "rss_peak_mb": 450.0 if settings["collector"] == "SERIAL" else 600.0,
        "output_bytes": OUTPUT_BYTES[settings["tables"]] * exports,
    }

    if settings["collector"] == "G1":
        measurements |= {"exit_code": 21, "exit_reason": "SIMULATION_ERROR", "simulate_s": math.nan}

    return measurements


@cache
def product_of_axes(traces: tuple[str, ...], repeats: int) -> pd.DataFrame:
    rows = []

    for size, trace in enumerate(traces, start=1):
        for values in product(*AXES.values()):
            settings = dict(zip(AXES, values))

            for repeat in range(1, repeats + 1):
                slower = 1.0 + 0.1 * (repeat - 1)
                run = measured(settings, size, slower)
                rows.append(row(trace, repeat=repeat, fragments=MEASURED["fragments"] * size, **settings, **run))

    return pd.DataFrame(rows)


def grid_frame(traces: tuple[str, ...] = ("surf", "borg"), repeats: int = 1) -> pd.DataFrame:
    return product_of_axes(traces, repeats).copy()


SEARCH_STEPS = {280: "OK", 140: "OOM", 210: "OK", 175: "OK"}
SEARCH_RISE = range(164, 242, 7)
SEARCH_MINIMUM = 157


def search_frame(traces: tuple[str, ...] = ("surf",)) -> pd.DataFrame:
    rows = []
    endings = SEARCH_STEPS | {heap: "OK" for heap in SEARCH_RISE}

    for size, trace in enumerate(traces, start=1):
        for heap, ending in endings.items():
            if ending == "OOM":
                run = {"exit_code": 3, "exit_reason": "OOM", "wall_s": 2.0, "simulate_s": math.nan}
            elif heap == min(SEARCH_RISE):
                run = {"wall_s": 6.0, "cpu_total_s": 30.0}
            else:
                run = {}

            rows.append(row(trace, heap_mb=heap, tables="NONE", fragments=MEASURED["fragments"] * size, **run))

    return pd.DataFrame(rows)


def old_format(frame: pd.DataFrame) -> pd.DataFrame:
    added_since = ["reference", "allocation_policy", "failure_model", "checkpoint_model"]
    return frame.drop(columns=added_since).assign(heap_factor=math.nan)


def write_csv(frame: pd.DataFrame, file: Path) -> None:
    frame.assign(reference=frame["reference"].map({True: "true", False: "false"})).to_csv(file, index=False)


def write_rows(frame: pd.DataFrame, directory: Path) -> None:
    (directory / "rows").mkdir(exist_ok=True)

    for index in range(len(frame)):
        run = frame.iloc[[index]]
        write_csv(run, directory / "rows" / f"{run['point'].item()}-{run['repeat'].item()}.csv")


DISPATCHED = {
    "experiments.csv": """experiment,experiment_id,state,runs,estimated_simulation_s,submitted_at,note
mix seeds 0-1,e1,succeeded,4,400.0,2026-12-19T16:00:00.000000Z,
""",
    "attempts.csv": """point,experiment,scenario,seed,trace,hosts,failure_model,tables,run_state,attempt,execution_id,outcome,reason,estimated_peak_memory_mb,estimated_s
surf-h16-seed0,mix seeds 0-1,0,0,surf,16,nofail,NONE,succeeded,1,first,succeeded,,100.0,50.0
surf-h16-seed1,mix seeds 0-1,0,1,surf,16,nofail,NONE,succeeded,1,first,succeeded,,100.0,50.0
borg-h16-seed0,mix seeds 0-1,1,0,borg,16,nofail,SERVICE_ONLY,succeeded,1,first,failed,oom,200.0,50.0
borg-h16-seed0,mix seeds 0-1,1,0,borg,16,nofail,SERVICE_ONLY,succeeded,2,again,succeeded,,400.0,50.0
borg-h16-seed1,mix seeds 0-1,1,1,borg,16,nofail,SERVICE_ONLY,succeeded,1,first,failed,oom,200.0,50.0
borg-h16-seed1,mix seeds 0-1,1,1,borg,16,nofail,SERVICE_ONLY,succeeded,2,again,succeeded,,400.0,50.0
""",
    "executions.csv": """execution_id,experiment,attempt,cores,memory_request_mb,time_limit_s,units,estimated_makespan_s,created_at,started_at,settled_at,state,reason,message
again,mix seeds 0-1,2,4,2274,180,2,50.0,2026-12-19T16:02:00.000000Z,,2026-12-19T16:04:30.000000Z,succeeded,ok,
first,mix seeds 0-1,1,6,3256,180,4,50.0,2026-12-19T16:00:06.000000Z,2026-12-19T16:00:36Z,2026-12-19T16:02:00.000000Z,failed,oom,
""",
    "capacity.csv": """time,total_cores,allocated_cores,total_memory_mb,allocated_memory_mb,slot_cores,slot_memory_mb,executions_queued,executions_submitted,executions_running
2026-12-19T16:00:00.000000000Z,64,0,32768.0,0.0,16,8192.0,0,0,0
2026-12-19T16:00:30.000000000Z,64,32,32768.0,0.0,16,8192.0,0,0,1
2026-12-19T16:03:00.000000000Z,64,0,32768.0,0.0,16,8192.0,0,0,0
""",
}


SECONDS_ALONE = {"surf": (100.0, 110.0, 120.0), "borg": (200.0, 200.0, 200.0)}
CURRENT_MODEL_MB = {"surf": 300.0, "borg": 900.0}


def alone_frame() -> pd.DataFrame:
    runs = [
        row(trace, tables="NONE", seed=seed, wall_s=seconds, predicted_heap_mb=CURRENT_MODEL_MB[trace])
        for trace, by_seed in SECONDS_ALONE.items()
        for seed, seconds in enumerate(by_seed)
    ]
    return pd.DataFrame(runs)


def write_dispatch(directory: Path, administrator: bool = True) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    for_everybody = ("experiments.csv", "attempts.csv")

    for name, text in DISPATCHED.items():
        if administrator or name in for_everybody:
            (directory / name).write_text(text)
