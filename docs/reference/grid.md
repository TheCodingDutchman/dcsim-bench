# Grid file

A grid file tells dcsim-bench what to measure.
It is a JSON file with one list of values for each *axis*.
An axis is one thing that can differ between two runs, such as the workload, the number of hosts
or the maximum heap size.
dcsim-bench measures every combination of the values that you list.

## Example

This is the example grid of the repository, `src/main/resources/grids/public.json`, shortened
to two workloads:

```json
{
  "workloads": [
    { "name": "bitbrains-small", "path": "src/test/resources/traces/bitbrains-small" },
    { "name": "surf_week", "path": "src/test/resources/traces/surf_week" }
  ],
  "hosts": [16, 64],
  "tables": ["ALL", "NONE"],
  "maxHeapMb": [4096, 1024, 256],
  "pointTimeoutMinutes": 30
}
```

It measures each of the two workloads on 16 and on 64 hosts, with and without output tables,
under three heap sizes.

## Axes

A grid has eleven axes.
Each axis is a key of the grid file, and its value is a list.

| Key | An entry is | Default |
|---|---|---|
| `workloads` | A trace to simulate, with a name. | Required. |
| `hosts` | A number of hosts. | Required, unless every workload sets its own. |
| `allocationPolicies` | A scheduler of OpenDC, with a name. | One entry named `mem`, the scheduler `Mem`. |
| `failureModels` | A failure model of OpenDC, with a name. | One entry named `nofail`, no failures. |
| `checkpointModels` | A checkpoint model of OpenDC, with a name. | One entry named `nockpt`, no checkpoints. |
| `exportIntervalMinutes` | The number of minutes between two exports. | `[5]` |
| `tables` | The output tables to write: `ALL`, `HOST_ONLY` or `NONE`. | `["ALL"]` |
| `sampleFractions` | The fraction of the trace to simulate, above 0 and at most 1. | `[1.0]` |
| `seeds` | The seed that a run starts from, 0 or more. | `[0]` |
| `collectors` | The garbage collector: `DEFAULT`, `SERIAL`, `G1` or `PARALLEL`. | `["DEFAULT"]` |
| `maxHeapMb` | A maximum heap size, in MiB. | Required. |

An axis that you leave out has one value, its default.
A list that you write replaces the default.

An *export* is the moment at which OpenDC writes the metrics of the simulation to its output
tables.
With `DEFAULT`, the JVM chooses the garbage collector.

Only the failure model draws from the seed.
The same failure model with another seed fails other hosts at other times, which can change the
cost of a run a lot.
Without failures, the seed changes nothing, and runs with different seeds are repeats.

With the current version of OpenDC, a run with a sample fraction below 1 may not end.
It can keep spinning on tasks that the sampling drew twice.
dcsim-bench then stops it at the time limit.

## Points

dcsim-bench turns the grid into *points*.
A point has one value for every axis.
The grid has one point for every combination of values.
An OpenDC experiment combines its topologies, workloads, allocation policies and failure models
in the same way.

To count the points of a grid:

1. Count the entries in the `hosts` list of each workload, and add these counts up.
   A workload without its own `hosts` uses the list of the grid.
   A [synthetic workload](../synthetic.md) counts once for each trace that it makes.
2. Multiply this sum by the number of entries on each of the other nine axes.

In the example above, both workloads use the `hosts` of the grid, which has two entries.
The sum is 4.
The grid has two entries in `tables` and three in `maxHeapMb`, and every other axis has one.
That makes 4 × 2 × 3 = 24 points.

!!! warning "The number of points grows fast"

    A second value on any axis other than `workloads` and `hosts` doubles the number of points.
    A second value on three of these axes makes eight times as many points.

    Run `plan` before you measure.
    It prints the number of points and runs nothing.

`plan` lists the points in the order in which `measure` runs them.
The order follows the table of the axes: the workload changes slowest and the heap size changes
fastest.

## Workloads and hosts

Each entry of `workloads` describes one workload: a trace, and the way OpenDC loads it.
An entry with `synthetic` describes traces that dcsim-bench generates, and stands for one workload
per trace.

| Key | Meaning |
|---|---|
| `name` | A short name for the workload. It appears in the point names. The results and the figures use it as the name of the trace. |
| `path` | The directory that holds `tasks.parquet` and `fragments.parquet`, relative to the directory you pass as `--traces`. The path must not contain a space, a `%` or a drive letter. |
| `efficient` | Set this to `true` to load the trace with the efficient trace loader of OpenDC. The tasks table must then have the column `num_fragments`. The default is `false`. |
| `synthetic` | The properties of traces to generate, in place of `path` and `efficient`. [Synthetic workloads](../synthetic.md) describes them. |
| `hosts` | The numbers of hosts to simulate this workload on. Optional. |

The `hosts` of the grid apply to every workload that does not set its own.
The `hosts` of a workload replace them for that workload.
In the following grid, bitbrains-small runs on 16 and on 64 hosts, and surf_week runs on 64 and
on 256 hosts:

```json
{
  "workloads": [
    { "name": "bitbrains-small", "path": "traces/bitbrains-small" },
    { "name": "surf_week", "path": "traces/surf_week", "hosts": [64, 256] }
  ],
  "hosts": [16, 64],
  "maxHeapMb": [4096]
}
```

If every workload sets its own `hosts`, you can leave out the `hosts` of the grid.

### Too few hosts

Any number of hosts is allowed for any workload.
dcsim-bench does not check that the hosts are enough for the trace.

Too few hosts for a trace is a valid point.
It simulates an under-provisioned datacenter, and this changes what the simulation costs.
To measure that case, list a small number of hosts like any other value.

## Schedulers, failures and checkpoints

Three axes hold settings of OpenDC itself: `allocationPolicies`, `failureModels` and
`checkpointModels`.
An entry on one of these axes has two keys.

| Key | Meaning |
|---|---|
| `name` | A short name that you choose. It appears in the point names and in the results. |
| `spec` | The setting itself, written exactly as in an OpenDC experiment file. |

dcsim-bench rejects a spec that contains a key OpenDC does not know.

The examples below list the default entry first and add a second entry.

### Schedulers

An allocation policy is the scheduler of OpenDC: it places the tasks on the hosts.
This list adds the scheduler `CoreMem`:

```json
"allocationPolicies": [
  { "name": "mem", "spec": { "type": "prefab", "prefabName": "Mem" } },
  { "name": "core-mem", "spec": { "type": "prefab", "prefabName": "CoreMem" } }
]
```

### Failure models

This list adds the failure model `G5k06Exp`, which is built into OpenDC:

```json
"failureModels": [
  { "name": "nofail", "spec": { "type": "none" } },
  { "name": "g5k", "spec": { "type": "prefab", "prefabName": "G5k06Exp" } }
]
```

### Checkpoint models

An entry without a `spec` means no checkpoints.
This list adds a model that writes a checkpoint every hour.
Writing one checkpoint takes 5 minutes.
Both times are text with a unit:

```json
"checkpointModels": [
  { "name": "nockpt" },
  { "name": "hourly", "spec": { "interval": "1 hours", "duration": "5 minutes" } }
]
```

### A name stands for its spec

dcsim-bench finds the results of a point by the name of the point.
That name contains the names of the entries, not their specs.

If you change a spec, change its name too.
Otherwise dcsim-bench takes the old results for results of the new spec, and does not measure
the point again.

## The heap

`maxHeapMb` is required.
Each value is the maximum heap size of a run, in MiB.
dcsim-bench passes it to the JVM of the run as `-Xmx<value>m`.

The heap size changes how a run goes:

- With a smaller heap, the JVM collects garbage more often.
- A run that does not fit into its heap ends with the exit reason `OOM`.
- If the heap is too small for the JVM to start, the run ends with the exit reason `UNKNOWN`.

Always list one heap size that is roomy for every trace.
The runs under the largest heap show how much memory a simulation needs when it has enough.
The figures about the memory that a trace needs use only these runs.

## Other keys

| Key | Meaning | Default |
|---|---|---|
| `pointTimeoutMinutes` | The time limit of a run, in minutes. dcsim-bench stops a run that takes longer and records the exit reason `TIMEOUT`. | 30 |
| `repeats` | The number of runs of each point. | 1 |

## Point names

The name of a point lists its value on each of the eleven axes, separated by hyphens.
A name always has all eleven parts, also for an axis that the grid file leaves out.

```text
bitbrains-small-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m
```

| Part | Axis | Meaning |
|---|---|---|
| `bitbrains-small` | `workloads` | The name of the workload. |
| `h16` | `hosts` | 16 hosts. |
| `mem` | `allocationPolicies` | The name of the scheduler entry. |
| `nofail` | `failureModels` | The name of the failure model entry. |
| `nockpt` | `checkpointModels` | The name of the checkpoint model entry. |
| `i5m` | `exportIntervalMinutes` | An export every 5 minutes. |
| `all` | `tables` | All output tables. |
| `s1.0` | `sampleFractions` | The whole trace. |
| `seed0` | `seeds` | Seed 0. |
| `default` | `collectors` | The garbage collector that the JVM chooses. |
| `x4096m` | `maxHeapMb` | A maximum heap of 4096 MiB. |

The names of the files of a run start with the point name, followed by the number of the run:
`bitbrains-small-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m-1`.

The name of a point depends only on its own values.
You can therefore add values to an axis later.
The points that you measured keep their names and their results, and `measure` runs only the
new points.
Add the new values after the first value of a list, because the first values decide the
[reference point](#the-reference-point).

## The reference point

A grid can have many points for one trace.
The [figures](figures.md) need one of them to start from, the *reference point* of the trace.
It is the point with:

- the first number of hosts of its workload;
- the first value of every other axis, except the heap;
- the largest heap.

The order of a list therefore matters.
Put the value that you see as the normal case first.
For `maxHeapMb` the order does not matter, because the largest value counts.

In the results, the column `reference` is `true` for every point that has these first values,
whatever its heap.
The figures choose the run with the largest heap among them.
This keeps the column correct when you later add a larger heap to the grid.

The column goes wrong when one of these first values changes, for example because you put a
new value in front of a list.
The points that you measured keep their `true`, and the new points get one too.
A trace then has two reference points, and the plotting tool stops without drawing a figure.
If you need another first value, measure into a new output directory.

A figure about one axis compares the reference point with the points that differ from it on
that axis only.
If that axis has one value, the figure has nothing to compare.
It is then skipped, or it shows only the reference point of each trace.
[Figures](figures.md#which-runs-a-figure-uses) says which.
A grid with many traces and one value on every other axis still gets the figures that compare
traces.

## What dcsim-bench checks

`plan` and `measure` check the grid file before they do anything else.
If the file has a problem, dcsim-bench prints it and runs nothing.

dcsim-bench reads the file first.
The reading stops at the first of these problems, and dcsim-bench prints only that one:

- text that is not JSON;
- an unknown key, also inside a `spec`;
- a required key that is missing;
- a value that cannot be read, such as a time in a unit that OpenDC does not know.

If the file can be read, dcsim-bench checks the following rules and prints all the problems
that it finds at once:

- No list is empty.
- Every workload has either a `path` or `synthetic` properties, and a number of hosts, its own or
  that of the grid.
- A name consists of letters, digits, `.`, `_` and `-`.
- No axis has the same name twice or the same value twice.
  Two entries with the same spec are the same value, even under different names.
- Every number is above zero, a seed is 0 or more, a sample fraction is at most 1, and `repeats`
  is at least 1.
- The properties of a synthetic workload make traces: each task has a fragment, and each fragment
  lasts at least a millisecond.
- No two workloads make traces of the same name.
- OpenDC accepts every spec.
- No two points have the same name.
- The grid has at most 100 000 points.

## The simulated datacenter

Every point simulates the same kind of datacenter, so that only the values on the axes differ:

- one cluster of identical hosts;
- 16 cores of 2 GHz and 128 GiB of memory in each host;
- one simulation, from the seed of the point.

The number of hosts and the scheduler come from the axes.
