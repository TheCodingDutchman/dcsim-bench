# dcsim-bench

Measures what OpenDC simulations cost over a grid of traces and settings.

## What it measures

One grid point is one isolated JVM that simulates exactly one scenario, with one seed, through the
OpenDC SDK at parallelism 1, and exits. No other simulation shares it, and it sees the whole node.
A point is one trace with one topology size, export interval, table set, sample fraction, collector
and heap; around each trace's base point every setting is varied alone. The profiler measures
each run from outside the JVM and records:

- how the JVM ended, its wall time and the seconds spent inside `simulate()`;
- CPU seconds by thread name, grouped into simulation (the runner's one fork-join worker), export
  writers, GC, JIT and other, and resident memory over time, sampled from `/proc` while it runs;
- heap after every collection, GC pauses, the share of Java samples spent loading, simulating,
  collecting telemetry and writing it, and optionally bytes by class, from a Flight Recorder
  recording;
- the peak report the run writes as it exits, the bytes of parquet it wrote, and what the shipped
  model predicts for the same run: the resource estimator opendc-web shipped with, frozen here as
  a baseline.

For each run the profiler writes `run.json` into the point's workspace, holding the point's
scenario and the traces root its trace is named under, and starts
`org.opendc.bench.run.RunScenarioKt` on that file from its own jars. Beside it the run writes its
parquet under `output/raw-output/0/seed=0/`, `simulated.json` once `simulate()` returns, and
`peak-memory.json` as it exits; the profiler adds `recording.jfr`, `jfr/` and `run.log`, and
removes the workspace once it has read the run.

Each run writes its row as a file of its own under `rows/`, whole or not at all, so jobs on
several nodes never share a file; `measurements.csv` is their merge, rebuilt whenever `measure`
ends. The series behind each row land in `timeline/`, `cpu/`, `components/` and `histogram/`. A
run's console output streams into its `run.log` while it runs; `logs/` keeps the last 500 lines
of a finished run and all of one that failed or was killed. A rerun skips every run that has a
row file.

A cell is empty where its figure could not be measured. `simulate_s` is the time inside
`simulate()`, empty unless the run finished; `wall_s` spans the JVM from start to exit.
`output_bytes` counts the parquet the run wrote, a killed run's partial output included.
`vm_hwm_mb` and `heap_peak_used_mb` come from the run's peak report, the kernel's resident
high-water mark and the heap pools' peak use; a run that ran out of memory or was killed writes
none. `active_processors` is the node's processor count, all of which the run sees. `exit_reason`
reads the exit:

| `exit_reason` | `exit_code` | When |
|---|---|---|
| `OK` | 0 | `simulate()` returned and `simulated.json` was written |
| `TIMEOUT` | 137 | killed by the profiler at the grid's `pointTimeoutMinutes` |
| `OOM` | 3 | out of heap, under `-XX:+ExitOnOutOfMemoryError` |
| `INVALID_SPEC` | 20 | the request was unreadable, or the scenario failed validation |
| `SIMULATION_ERROR` | 21 | the simulation threw, a missing trace among the causes |
| `UNKNOWN` | other, or 0 | any other exit, or an exit 0 that left no readable `simulated.json` |

## Building against OpenDC

dcsim-bench depends on the OpenDC SDK alone, `org.opendc.sdk:opendc-sdk-model` and
`opendc-sdk-runner`, as published to maven local. Every `org.opendc*` module resolves from maven
local only, so a missing publish fails the build, and every other dependency from Maven Central.
Publish an OpenDC checkout first, from its root:

```
./gradlew publishToMavenLocal
```

The version built against is `opendcVersion` in `gradle.properties`, `3.0-SNAPSHOT`; pass
`-PopendcVersion=...` to a task to build against another published version.

## Commands

```
./gradlew installDist
build/install/dcsim-bench/bin/dcsim-bench plan --grid src/main/resources/grids/public.json --traces .
build/install/dcsim-bench/bin/dcsim-bench measure --grid <grid> --traces <root> --out <dir> [--work <dir>] [--max-points N] [--histogram] [--keep-recordings] [--only id,...]
build/install/dcsim-bench/bin/dcsim-bench inspect <trace dir>...
build/install/dcsim-bench/bin/dcsim-bench recordings <out>/recordings --out <out>
```

`plan` reads parquet footers and lists every point with the heap it will get; it runs nothing.
`recordings` re-reads the recordings a `--keep-recordings` run kept and rewrites `components/` and
`histogram/` from them, for when the reading has been corrected since the run.
`--work` is where a point's workspace lives while it is measured, `<out>/work` unless given:
node-local storage on a cluster, so that timings do not pay for a shared file system. Gradle
tasks run from the repository root; `profile` measures the public grid on this machine into
`build/profiler`.

A grid is JSON: traces with their host counts, plus the axes `exportIntervalMinutes`, `tables`,
`sampleFractions`, `collectors` and `heapFactors`, each with a default, and `measureHeapMb`,
`pointTimeoutMinutes` and `repeats`. There is no parallelism axis: a grid that still has a
`parallelism` key fails to decode until the key is removed. A trace's `path` is resolved under
`--traces` and read as a URI, so it holds no spaces, `%` or drive letter.
`src/main/resources/grids/public.json` is the committed example, over the four public traces
committed under `src/test/resources/traces`. A grid naming proprietary traces lives outside this
repository, such as in the OpenDC checkout's gitignored `traces/`.

## Figures

The plotting package is a uv project at the repository root: sources in
`src/main/python/dcsim_bench_plots`, tests in `src/test/python`, its command `dcsim-bench-plots`.
Gradle drives it:

| Task | Does |
|---|---|
| `uvSync` | `uv sync --frozen` |
| `pythonTest` | `uv run pytest` |
| `plots` | renders `build/profiler` into `build/profiler/figures`, PDF and PNG |
| `uvBuild`, `uvExport` | the wheel and pinned requirements under `build/python` |
| `das5Bundle` | `build/distributions/dcsim-bench-das5.tar`, the distribution and the wheel under `dcsim-bench/` |

Each figure is one module with a named transform that computes exactly what is drawn:

| Figure | Shows | Transform |
|---|---|---|
| `cores` | cores a run keeps busy, stacked by thread group | `cores_by_group` |
| `components` | share of Java samples loading, simulating, collecting telemetry and writing tables, with export and with no tables | `component_shares` |
| `fit` | measured against predicted, heap and time, every run of a whole trace, with the diagonal and a 2x band; killed runs as hollow triangles at the time limit | `predicted_and_measured` |
| `headroom` | share of the predicted heap left unused by the live data, per trace, the median over serial uncapped runs | `unused_share` |
| `sampling` | heap and wall time at a sample fraction relative to the whole trace | `relative_to_full` |
| `export` | wall time and output size per export setting, from no export to every table every minute; killed runs as hollow bars at the time limit | `export_points`, `ordered_settings` |
| `throughput` | simulated days and fragments per wall-clock second, with and without export | `rates` |
| `topology` | wall time at each host count the same workload ran on, bars grouped by trace; killed runs as hollow bars at the time limit | `time_by_hosts` |
| `footprint` | resident memory over live heap under each collector | `resident_and_live` |
| `timeline` | resident memory and heap after GC over one run per trace, a killed base run named as such | `base_timelines`, `killed_bases`, `without_exit_sample` |
| `composition` | each kind of object's share of the live heap, one panel per trace, bars coloured green to red as a kind takes over | `heap_groups`, `heap_shares` |

`cores` and `sampling` need a trace's finished base run, so a trace whose base run was killed at
the time limit shows no data in them; `components` and `throughput` show whichever of the base run
and the no-tables run finished, and `footprint` the SERIAL and G1 runs that finished; `fit`,
`export` and `topology` draw a killed run as a hollow mark at the limit, and `headroom`,
`composition` and `timeline` use whatever runs and recordings the trace has.

Axes step evenly: linear with regular steps, or logarithmic with one label per decade where the
values span two decades or where ratios are the point. The histogram behind `composition` is
taken by the JVM after the fullest collection that counted objects and lists the classes above
half a percent of the heap at that moment (`ObjectCountCutOffPercent`); the shares are of what it
listed.

## DAS-5

`das5/README.md` states what is uploaded where and what runs; `das5/profile.sbatch` is the job.

