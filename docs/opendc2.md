# Measure OpenDC 2

DCSim-Bench can measure two releases of OpenDC.

OpenDC 3
:   The current release, which DCSim-Bench runs through its SDK.
    Everywhere else in this documentation, OpenDC means this release.

OpenDC 2
:   The release before it.

By default, a run simulates its point on OpenDC 3.
With the option `--opendc2`, it simulates the point on OpenDC 2.

This page shows how to use the option, and what differs in the results.

## Before you start

The build needs OpenDC 2 in your local Maven repository.
[Set up](setup.md#publish-opendc-2) shows how to publish it there.

## Measure a grid

Add `--opendc2` to `measure`:

```bash
dcsim-bench measure --grid src/main/resources/grids/public.json --traces . \
    --out build/profiler-opendc2 --opendc2 --max-points 5
```

`experiments find-min-memory` takes the same option.
Its search still starts at the memory that OpenDC 3 predicts for the point, and never tries more
than twice that.
If OpenDC 2 needs more, the search ends without a finished run.

## One output directory for each release

Give the runs on OpenDC 2 an output directory of their own, such as `build/profiler-opendc2`.

A row does not record which release simulated its run.
DCSim-Bench therefore writes the release to the file `simulator.txt` in the output directory,
and an output directory takes the runs of one release only.
`measure`, `experiments find-min-memory` and `recordings` stop when the directory belongs to the
other release.
A directory keeps its release even when no run in it has finished.
To use such a directory for the other release, delete `simulator.txt`.

An output directory from before this file existed holds rows and no `simulator.txt`.
DCSim-Bench reads it as a directory of OpenDC 3.
If its rows are of runs on OpenDC 2, create `simulator.txt` in it with the content `OPENDC2`.

The plotting tool reads the directory as it reads one of OpenDC 3:

```bash
uv run dcsim-bench-plots build/profiler-opendc2 build/profiler-opendc2/figures
```

A figure that shows a prediction shows the one for OpenDC 3.

## Run on DAS-5

Set `OUT` to a directory of its own before you submit.
Then put the command and the option after the name of the job script, as for an
[experiment](das5.md#run-an-experiment):

```bash
export OUT=/var/scratch/$USER/dcsim-bench/out-opendc2
sbatch --time=00:40:00 --array=1-<N>%4 $BENCH_HOME/das5/profile.sbatch measure --opendc2
```

If tasks fail or run out of time, submit the same command again with the same `OUT`.
The array then measures only the runs that are missing.

On your own machine, download the results to a directory of their own as well:

```bash
rsync -a --exclude logs/ $DAS:/var/scratch/$DAS_USER/dcsim-bench/out-opendc2/ build/profiler-opendc2/
```

## The same traces for both releases

Use the traces that you use for OpenDC 3, with the memory of each task in MiB.

OpenDC 2 reads that memory, the column `mem_capacity`, in kB.
DCSim-Bench therefore gives each run on OpenDC 2 a copy of the tasks table with the memory in
kB, so that a task asks both releases for the same memory.
It writes the copy before it starts the clock of the run.
For the largest task table that was tried, 2.9 million tasks, the copy took less than 3 seconds.

Do not pass a trace that already holds kB.
Its tasks would ask for a thousand times their memory, and OpenDC 2 would drop every task that
fits no host.

## What a grid may contain

DCSim-Bench translates the scenario of each point to an experiment file of OpenDC 2.
On two axes it translates only some types of entries:

- on `allocationPolicies`, a scheduler of the type `prefab`;
- on `failureModels`, a failure model of the type `none` or `prefab`.

If the grid holds an entry of another type on one of these axes, `measure --opendc2` names the
entry and runs nothing.

A prefab is passed on by its name.
If OpenDC 2 does not know the name, it rejects the experiment, and the run ends with the exit
reason `INVALID_SPEC`.

## What differs in the results

The [output files](reference/output.md) have the same columns for both releases.
The following columns mean something else for a run on OpenDC 2.

`loader`
:   OpenDC 2 has one trace loader, which also reads a workload that sets `efficient`.
    The column is always `trace`.

`tables`
:   OpenDC 2 writes at most five output tables: host, task, service, power source and battery.
    It has no table for clusters and none for datacenters, so `ALL` writes five tables.

`cpu_simulation_s`
:   OpenDC 2 simulates on the main thread of the JVM.
    That thread also starts the JVM and reads the experiment, so the column includes this work.
    With OpenDC 3, the same work is part of `cpu_other_s`.

`output_bytes`
:   Both releases write a few files besides the tables, and these count as output.
    With the tables `NONE`, a run on OpenDC 3 writes about 8 kB and a run on OpenDC 2 about 1 kB.

`predicted_heap_mb` and `predicted_seconds`
:   The prediction is the one that OpenDC 3 makes for the point.
    It was not made for OpenDC 2.

## Runs with a failure model do not repeat

On OpenDC 2, two runs of one point with a failure model do not simulate the same failures, even
with the same seed.
A failure starts at the same simulated time in both runs.
OpenDC 2 then draws how many hosts fail, and which ones, from two random generators that ignore
the seed.

Four repeats of bitbrains-small on 16 hosts with the failure model `G5k06Exp` each wrote a
different amount of output, from 4.1 to 4.2 MB.
Without a failure model, the repeats wrote exactly the same number of bytes.
Treat the spread between repeats as part of such a result.

On OpenDC 3, a run with a failure model does repeat for its seed.

## Read kept recordings again

`recordings` reads the files that `measure --keep-recordings` kept, and writes the files in
`components/` and `histogram/` again.
A recording does not say which release it comes from.
For recordings of runs on OpenDC 2, add `--opendc2`:

```bash
dcsim-bench recordings build/profiler-opendc2/recordings --out build/profiler-opendc2 --opendc2
```

## How it works

OpenDC 2 and OpenDC 3 give many of their classes the same names, so one JVM cannot load both.
A run on OpenDC 2 therefore has a class path of its own: the classes of DCSim-Bench and the
libraries of OpenDC 2, without the SDK.
The installed tool keeps these libraries in `lib-opendc2/`, beside the `lib/` directory of its
own libraries.

The profiler measures the run in the same way as a run on OpenDC 3.
[How a run is measured](reference/how-it-works.md) describes the steps.
Four things differ:

- The file `run.json` holds an experiment file of OpenDC 2 with one scenario.
- The file `topology.json`, also in the working directory, holds the topology.
  An experiment of OpenDC 2 names its topology by the path of a file.
- The directory `trace/` holds the trace that the run reads: the copy of the tasks table, and a
  link to the fragments table of your trace.
- The command of the run names a different main class, `org.opendc.bench.run.RunOpendc2ScenarioKt`.
