# Synthetic workloads

A real trace mixes many properties at once: its number of tasks, its fragments, the length of its
tasks, how many run at the same time.
To learn what one property costs, you need traces that differ in that property alone.
DCSim-Bench generates such traces.

This page shows how to describe them in a grid, what the generated traces look like, and where
they are written.

## A synthetic workload

A workload in a grid either points to a stored trace with `path`, or describes generated traces
with `synthetic`.
This is the example grid `src/main/resources/grids/synthetic.json`:

```json
{
  "workloads": [
    {
      "name": "mix",
      "synthetic": {
        "tasks": [100, 10000],
        "fragments": [1000000],
        "efficient": [false, true]
      },
      "hosts": [64]
    }
  ],
  "failureModels": [
    { "name": "nofail", "spec": { "type": "none" } },
    { "name": "G5k06Exp", "spec": { "type": "prefab", "prefabName": "G5k06Exp" } }
  ],
  "seeds": [0, 1],
  "tables": ["NONE"],
  "maxHeapMb": [1024],
  "pointTimeoutMinutes": 10
}
```

Every property under `synthetic` is a list.
The workload stands for one trace for each combination of the values.
Here that makes 2 × 1 × 2 = 4 traces: 100 and 10,000 tasks, each with a million fragments, each
read by both loaders of OpenDC.
Each trace is a workload of its own, with the hosts of its entry, and meets every value of the
other axes.

Run `plan` to see the traces and the points:

```bash
dcsim-bench plan --grid src/main/resources/grids/synthetic.json
```

```text
mix-t100-f1M: 100 tasks, 1000000 fragments, 3600 s of simulated time, generated
mix-t100-f1M-eff: 100 tasks, 1000000 fragments, 3600 s of simulated time, generated
...
4 workload-host pairs x 2 failureModels x 2 seeds
16 points, 1 repeat(s) each
```

`plan` generates nothing, so it is quick for any size.

## Properties

| Property | Meaning | Default |
|---|---|---|
| `tasks` | The number of tasks. | Required. |
| `fragments` | The number of fragments in the whole trace. They are spread evenly over the tasks. | Give this or `fragmentsPerTask`. |
| `fragmentsPerTask` | The number of fragments of each task. | Give this or `fragments`. |
| `taskMinutes` | How long each task runs, in minutes. | `[60]` |
| `tasksAtOnce` | How many tasks run at the same time when the hosts are enough. | `[1000]` |
| `cores` | The cores of each task, from 1 to 16. | `[1]` |
| `steady` | `true` gives every fragment of a task the same CPU usage. `false` changes the usage at every fragment. | `[false]` |
| `staggered` | `true` makes the tasks change their usage at different moments. `false` makes them change it together. | `[false]` |
| `gpu` | `true` adds GPU columns, with a GPU usage on every fragment. | `[false]` |
| `efficient` | `true` reads the trace with the efficient loader of OpenDC. | `[false]` |

A workload with `synthetic` has no `path`.
It lists its loaders under `synthetic`, not with the key `efficient` of a stored trace.

## What a generated trace looks like

- **Fragments.** The fragments are spread evenly over the tasks.
  If the total is not a multiple of the tasks, the first tasks get one fragment more.
  A task runs for `taskMinutes`, and its fragments have equal lengths.
  The last fragment takes what the division leaves.
- **Submissions.** The tasks are submitted at even intervals, so that `tasksAtOnce` of them run at
  the same time.
  With at least as many tasks at once as there are tasks, all are submitted at the start.
  Too few hosts make tasks wait, as with a stored trace.
- **Moments of change.** Without `staggered`, every submission falls on a multiple of the
  fragment length.
  All tasks then change their usage at the same moments, as in a trace that was sampled every few
  minutes.
  With `staggered`, task *i* starts *i* milliseconds after its even interval.
  No two tasks then change their usage at the same moment, as in a trace of jobs.
- **Size of a task.** A task asks for its cores and 4096 MiB of memory per core.
  A simulated host has 16 cores and 128 GiB, so its cores run out before its memory does.
- **Usage.** A CPU usage is one of 63 even steps of the capacity of the task's cores, so it is
  never zero and never full.
  The few distinct values compress the way the values of a real trace do.
- **GPU.** A GPU trace gives each task one GPU of 1000 MHz, and every fragment a GPU usage.
  The simulated hosts have no GPUs, as in the DAS-5 runs of `marconi`.
  The GPU columns cost memory and time, but no GPU does any work.
- **The same files every time.** The usages follow from the task number alone.
  A name therefore always stands for the same files.

The files follow the v6_2 workload schema of
[opendc-traces](https://github.com/atlarge-research/opendc-traces): the required columns cannot
hold an empty value, and the times are milliseconds.
The tasks are in the order of their submission, the fragments of a task are together, and the
tasks table has the column `num_fragments`.
Both loaders of OpenDC can therefore read the same files.

## Names

The name of a generated trace starts with the name of its entry, its tasks and its fragments.
A part follows for each property that is not at its default:

| Part | Property |
|---|---|
| `t10k` | 10,000 tasks. |
| `f1M` | A million fragments in the trace. |
| `d6m` | Tasks of 6 minutes. |
| `a100` | 100 tasks at once. |
| `c16` | Tasks of 16 cores. |
| `steady` | One usage for all fragments of a task. |
| `stag` | Staggered. |
| `gpu` | GPU columns. |
| `eff` | The efficient loader. |

A count that is a whole number of thousands or millions ends in `k` or `M`.
An example is `mix-t10k-f1M-d6m-a100-c16-steady-stag-gpu-eff`.

The name is the name of the workload in the point names, and the column `trace` of the results
holds it.
To join the properties to the results, print them:

```bash
dcsim-bench workloads --grid src/main/resources/grids/synthetic.json
```

This prints one CSV row per trace of the grid, with its loader, tasks, fragments, span and
properties.
A stored trace in the same grid gets a row too, with the properties left empty.

## Where the traces are written

`measure` and `find-min-memory` generate a trace on the disk of `--work`, just before the first
of its points runs.
The two loaders of a trace share its files.
When the next trace is due, the files of the previous one are removed.
When the command ends, nothing is left.

A trace of 10 million fragments takes a few seconds to write, and up to about 30 MB of disk.

On DAS-5, each job generates its own trace on the local disk of its node.
A grid of synthetic workloads therefore needs no traces uploaded.

To look at the files of a grid yourself, write them to a directory of your choice:

```bash
dcsim-bench generate --grid src/main/resources/grids/synthetic.json --out build/traces
```

With `--only <name>,<name>` it writes only the traces with these names.

## Limits

- A generated trace is read right after it was written, from the page cache of the operating
  system.
  A stored trace may come from the disk, so its loading can take longer.
- The demand on a host never exceeds its capacity.
  A real trace can ask for more, and OpenDC then shares the capacity among the tasks, which costs
  time of its own.
- Every task of a trace is alike, and the usages are random steps.
  A real trace has tasks of many sizes and lengths.
