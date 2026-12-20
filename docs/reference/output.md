# Output files

`measure` writes everything into the output directory that you pass as `--out`.
This page describes the files in it.

## Layout

A run is named after its point and its number, as in
`bitbrains-small-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m-1`.
Every file of a run has that name.

| Path | Contents |
|---|---|
| `measurements.csv` | All runs, with one row for each run. |
| `rows/<run>.csv` | The row of one run. |
| `timeline/<run>.csv` | The memory use of the run over time. |
| `cpu/<run>.csv` | The CPU time of each thread of the run. |
| `components/<run>.csv` | Where the Java code of the run spent its time. |
| `histogram/<run>.csv` | The classes that filled the heap. Written only with `--histogram`. |
| `logs/<run>.log` | The console output of the run. |
| `recordings/<run>.jfr` | The Java Flight Recorder file of the run. Written only with `--keep-recordings`. |
| `simulator.txt` | The release of OpenDC that simulated the runs: `OPENDC3` or `OPENDC2`. |

DCSim-Bench first writes the row of a run to its own file in `rows/`.
It builds `measurements.csv` from these files each time `measure` ends.
Because every run has a file of its own, several jobs can write to the same output directory at
the same time.

A run that has a file in `rows/` counts as done, and `measure` skips it.
To measure a run again, delete its file in `rows/`.

A row does not say which release of OpenDC simulated its run.
An output directory therefore takes the runs of one release, which `simulator.txt` names.
`measure` stops when the directory belongs to the other release.
[Measure OpenDC 2](../opendc2.md) describes the two releases.

### Results of an older version

A row that an older version of DCSim-Bench wrote has other columns.
`measure` ignores such a row: the row does not count as done, and it is left out of
`measurements.csv`.
The plotting tool ignores it too.
If a directory holds only such rows, the plotting tool stops and says so.
After you upgrade DCSim-Bench, use a new output directory.

The column `seed` is the one exception for the plotting tool.
A result from before the seed axis has no such column, and the plotting tool reads it as seed 0,
which every run used then.

## Columns of `measurements.csv`

A cell is empty when DCSim-Bench could not measure the value.
For example, a run that was stopped at the time limit has no time for the simulation.

Memory sizes are in MiB.
One MiB is 1024 × 1024 bytes.

### The point

| Column | Meaning |
|---|---|
| `point` | The name of the point. |
| `repeat` | The number of the run, starting at 1. |
| `reference` | `true` if the point has the first value on every axis other than the workload and the heap, and `false` if not. The figures use this column to find the [reference point](grid.md#the-reference-point) of a trace. |
| `trace` | The name of the workload. For a synthetic workload, the name of its trace, such as `mix-t100-f1M`. |
| `tasks` | The number of tasks in the trace. |
| `fragments` | The number of fragments in the trace. |
| `span_s` | The simulated time that the trace covers, in seconds. |
| `hosts` | The number of hosts. |
| `allocation_policy` | The name of the scheduler entry. |
| `failure_model` | The name of the failure model entry. |
| `checkpoint_model` | The name of the checkpoint model entry. |
| `export_interval_s` | The time between two exports, in seconds. |
| `tables` | The output tables that the run writes: `ALL`, `HOST_ONLY` or `NONE`. |
| `sample_fraction` | The fraction of the trace that the run simulates. |
| `seed` | The seed that the run started from. |
| `loader` | The trace loader: `trace` or `efficient-trace`. |
| `active_processors` | The number of processors that the run can use. |
| `collector` | The garbage collector. |
| `heap_mb` | The maximum heap size of the run. This is the value of the point on the heap axis, `maxHeapMb`. |

The columns `allocation_policy`, `failure_model` and `checkpoint_model` hold the names that the
[grid file](grid.md#schedulers-failures-and-checkpoints) gives to its entries.
The spec of an entry is not in the results.

### The prediction

| Column | Meaning |
|---|---|
| `predicted_heap_mb` | The peak memory that OpenDC predicts for the point. |
| `predicted_seconds` | The CPU time that OpenDC predicts for the point, in seconds. |

OpenDC can estimate the cost of a simulation before it runs it.
DCSim-Bench contains a fixed copy of that estimator, so that you can compare its predictions
with the measurements.
For a point with failures or checkpoints, the predicted time includes the surcharge that the
estimator adds for them.

### Time

| Column | Meaning |
|---|---|
| `exit_code` | The exit code of the JVM. |
| `exit_reason` | How the run ended. See [Exit reasons](#exit-reasons). |
| `wall_s` | The time from the start of the JVM to its exit, in seconds. |
| `simulate_s` | The time that the simulation itself took, in seconds. Empty unless the run finished. |
| `cpu_total_s` | The CPU time of all threads, in seconds. |
| `cpu_simulation_s` | The CPU time of the simulation thread. This thread loads the trace, simulates it and collects the metrics. |
| `cpu_writer_s` | The CPU time of the threads that write the output tables. |
| `cpu_gc_s` | The CPU time of the garbage collector. |
| `cpu_jit_s` | The CPU time of the just-in-time compiler. |
| `cpu_other_s` | The CPU time of all other threads. |

### Memory

| Column | Meaning |
|---|---|
| `rss_peak_mb` | The highest resident memory that DCSim-Bench saw while the run was running. |
| `vm_hwm_mb` | The highest resident memory according to the kernel. The run reports it when it exits. |
| `heap_peak_used_mb` | The highest heap use according to the JVM. The run reports it when it exits. |
| `heap_after_gc_peak_mb` | The highest heap use directly after a garbage collection. This is the best estimate of the memory that the simulation really needs. |
| `gc_pause_s` | The total time that garbage collection paused the run, in seconds. |
| `gc_count` | The number of garbage collections. |

Resident memory is the physical memory that the process of the run holds.

A run that ran out of memory or was stopped cannot report anything when it exits.
Its cells for `vm_hwm_mb` and `heap_peak_used_mb` are empty.

### Output and Java code

| Column | Meaning |
|---|---|
| `output_bytes` | The size of the output that the run wrote, in bytes. This includes the partial output of a run that was stopped. |
| `java_loading_share` | The share of the Java samples in code that loads the trace. |
| `java_simulating_share` | The share of the Java samples in code that simulates. |
| `java_exporting_share` | The share of the Java samples in code that collects metrics or writes them to the output tables. |
| `java_other_share` | The share of the Java samples in any other code. |

Java Flight Recorder takes a sample of the running Java code at a regular interval.
The four shares say where these samples fell, and they add up to 1.

## Exit reasons

| `exit_reason` | `exit_code` | Meaning |
|---|---|---|
| `OK` | 0 | The simulation finished. |
| `TIMEOUT` | 137 | DCSim-Bench stopped the run at the time limit of the grid, `pointTimeoutMinutes`. |
| `OOM` | 3 | The run ran out of heap. |
| `INVALID_SPEC` | 20 | The run could not read its input, or the scenario was not valid. |
| `SIMULATION_ERROR` | 21 | The simulation failed with an error. A missing trace is one possible cause. |
| `UNKNOWN` | Any other | The run ended in a way that DCSim-Bench does not know. |

A run with exit code 0 also gets the reason `UNKNOWN` if it did not report the time of its
simulation.
A JVM that could not start, for example because its heap is too small, gets the reason
`UNKNOWN` too.

## Files of a run

### `timeline/`

The memory use of the run over time.

| Column | Meaning |
|---|---|
| `t_s` | The time since the start of the run, in seconds. |
| `kind` | `rss` for resident memory, or `heap_after_gc` for the heap use directly after a garbage collection. |
| `mb` | The memory, in MiB. |

DCSim-Bench reads the resident memory five times per second.

### `cpu/`

The CPU time of the run by thread name.
Threads with the same name are added up.

| Column | Meaning |
|---|---|
| `thread` | The name of the thread, as the kernel reports it. The kernel cuts a name off after 15 characters. |
| `group` | The group that DCSim-Bench puts the thread in: `SIMULATION`, `WRITER`, `GC`, `JIT` or `OTHER`. |
| `cpu_s` | The CPU time, in seconds. |

The `cpu_` columns of `measurements.csv` are the sums of these groups.

### `components/`

The share of the Java samples in each part of the run.

| Column | Meaning |
|---|---|
| `component` | `LOADING`, `SIMULATING`, `COLLECTING`, `WRITING` or `OTHER`. |
| `share` | The share of the samples, between 0 and 1. |

`COLLECTING` is the code that collects the metrics, and `WRITING` is the code that writes them
to the output tables.
In `measurements.csv`, the column `java_exporting_share` is the sum of both.

### `histogram/`

The classes whose objects filled the heap, with the largest first.

| Column | Meaning |
|---|---|
| `class` | The name of the class. The JVM writes array types in a short form, such as `[J` for an array of `long`. |
| `count` | The number of objects. |
| `bytes` | The size of these objects, in bytes. |

The JVM counts the objects after a garbage collection.
The file holds the count from the collection that left the most data on the heap.
The JVM leaves out a class that takes less than 0.5% of the heap.

### `logs/`

The console output of the run.
For a run that finished, the file holds the last 500 lines.
For a run that failed or was stopped, the file holds every line.
