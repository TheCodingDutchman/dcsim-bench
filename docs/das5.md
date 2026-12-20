# Run on DAS-5

[DAS-5](https://www.cs.vu.nl/das5/) is a Dutch research cluster.
This page shows how to measure a grid there, with one compute node for each run.
Use DAS-5 when a trace needs more memory or time than your own machine has.

You build a bundle, upload it together with your traces, submit the jobs, and download the
results.

## Before you start

You need:

- an account on DAS-5 and SSH access to its head node, `fs0.das5.cs.vu.nl`;
- a working [local setup](setup.md);
- your traces, and a [grid file](reference/grid.md) that names them.

The commands on your own machine use two variables.
Set them first:

```bash
export DAS_USER=<your user name on DAS-5>
export DAS=$DAS_USER@fs0.das5.cs.vu.nl
```

If you reach DAS-5 through a jump host, add the SSH options that you normally use.

## Layout on DAS-5

Everything goes into one directory on the scratch file system,
`/var/scratch/$DAS_USER/dcsim-bench/`:

| Path | Contents |
|---|---|
| `dcsim-bench/` | The unpacked bundle: the command-line tool, the job script and the plotting tool. |
| `traces/` | Your traces. |
| `grid.json` | Your grid file. |
| `out/` | The results, which the jobs write. |

The trace paths in `grid.json` are relative to this directory.

## 1. Build the bundle

In the DCSim-Bench checkout on your own machine, run:

```bash
./gradlew das5Bundle
```

This writes `build/distributions/dcsim-bench-das5.tar`, which is about 120 MB.
More than half of it is the libraries of OpenDC 2, which a run with `--opendc2` needs.
The bundle contains no traces.

## 2. Upload the bundle, the traces and the grid

Create the directory and upload the bundle:

```bash
ssh $DAS mkdir -p /var/scratch/$DAS_USER/dcsim-bench/out
scp build/distributions/dcsim-bench-das5.tar $DAS:/var/scratch/$DAS_USER/dcsim-bench/
```

Then upload your traces and your grid file.
The following example uploads five traces and a grid file from the `traces` directory of an
OpenDC checkout:

```bash
cd <your OpenDC checkout>
rsync -aR traces/solvinity/bitbrains-full traces/borg_day traces/surf traces/borg_week \
    traces/marconi $DAS:/var/scratch/$DAS_USER/dcsim-bench/
scp traces/profiler-grid.json $DAS:/var/scratch/$DAS_USER/dcsim-bench/grid.json
```

The option `-R` makes `rsync` keep the path of each trace, so that the trace paths in the grid
file still match.

A grid of [synthetic workloads](reference/synthetic.md) needs no traces.
Each job generates its trace on the local disk of its node, so upload only the grid file.

The grid file of this example gives each trace its own numbers of hosts, and one heap size:

```json
{
  "workloads": [
    { "name": "bitbrains-full", "path": "traces/solvinity/bitbrains-full", "hosts": [64, 256, 1024] },
    { "name": "borg_day", "path": "traces/borg_day", "hosts": [200, 800] },
    { "name": "surf", "path": "traces/surf", "hosts": [277, 1000] },
    { "name": "borg_week", "path": "traces/borg_week", "hosts": [500, 1534] },
    { "name": "marconi", "path": "traces/marconi", "hosts": [972] }
  ],
  "maxHeapMb": [48000],
  "pointTimeoutMinutes": 30
}
```

It has 3 + 2 + 2 + 2 + 1 = 10 points.

## 3. Unpack and check

Log in to the head node with `ssh $DAS`, and run:

```bash
cd /var/scratch/$USER/dcsim-bench
tar xf dcsim-bench-das5.tar
module load java/jdk-21
dcsim-bench/bin/dcsim-bench plan --grid grid.json --traces .
```

`plan` runs no simulation, so you may run it on the head node.
It fails if the grid file has a problem or if it cannot read one of your traces.
Its last line shows the number of points, which you need in the next step.
For the example grid, the last line is:

```text
10 points, 1 repeat(s) each
```

## 4. Submit the jobs

On the head node, tell the job script where everything is:

```bash
export BENCH_HOME=/var/scratch/$USER/dcsim-bench/dcsim-bench
export GRID=/var/scratch/$USER/dcsim-bench/grid.json
export TRACES=/var/scratch/$USER/dcsim-bench
export OUT=/var/scratch/$USER/dcsim-bench/out
```

Then submit one job array that has one task for each point.
Replace `<N>` with the number of points, which is 10 for the example grid:

```bash
sbatch --time=00:40:00 --array=1-<N>%4 $BENCH_HOME/das5/profile.sbatch
```

Each task reserves a whole node and measures one point on it.
The suffix `%4` lets at most four tasks run at the same time.

Two more variables turn on optional measurements.
Put them in front of `sbatch` to use them:

| Variable | Effect |
|---|---|
| `HISTOGRAM=1` | Also record which classes fill the heap. This is the option `--histogram` of `measure`. |
| `KEEP_RECORDINGS=1` | Keep the Java Flight Recorder file of each run in `$OUT/recordings`. This is the option `--keep-recordings` of `measure`. |

### A grid with more than 1000 points

SLURM limits the index of an array task.
To see the limit, run `scontrol show config | grep MaxArraySize` on the head node.
By default it is 1001, so an index goes up to 1000.

For a larger grid, submit one array for each block of 1000 points.
The variable `POINT_OFFSET` is added to the index of each task.
This submits points 1001 to 2000:

```bash
POINT_OFFSET=1000 sbatch --time=00:40:00 --array=1-1000%4 $BENCH_HOME/das5/profile.sbatch
```

!!! warning "Time limits on DAS-5"

    DAS-5 accepts a job of 40 minutes only between 20:00 and 08:00.
    During the day, the limit is 15 minutes.

    To measure during the day, submit with `--time=00:15:00` and set `pointTimeoutMinutes` in
    your grid file to 12.
    The time limit of the job must always be a few minutes longer than `pointTimeoutMinutes`,
    because a task that SLURM cancels writes no result.

### Run an experiment

The job script runs `measure` unless you give it another command.
Put the command after the name of the script.
The following array searches for the smallest heap of each point:

```bash
sbatch --time=00:40:00 --array=1-<N>%4 $BENCH_HOME/das5/profile.sbatch \
    experiments find-min-memory --increase-after
```

A task runs the whole search for its point, and it writes the results only at the end.
All the runs of a search must therefore fit into the time limit of one job.

The search stops when the heap that failed and the heap that finished are less than 64 MiB apart.
For a smaller trace, ask for a finer search with `--tolerance-mb`, for example
`experiments find-min-memory --increase-after --tolerance-mb 8`.
Each halving of the distance adds one run to the search.

Give an experiment an output directory of its own.
Its runs are named like the points of a grid, so they would mix with your measurements.

## 5. Wait, and resubmit until all results exist

To see the tasks that are queued or running, and to count the results so far, run:

```bash
squeue -u $USER
ls $OUT/rows | wc -l
```

The results are complete when the count equals the number of points.
If your grid file sets `repeats`, each point has that many results.
If results are missing after all tasks have ended, submit the same `sbatch` command again.
A task whose point already has a result ends within a minute and runs nothing, so you can
resubmit as often as you need to.

A run that takes longer than `pointTimeoutMinutes` is stopped and gets the exit reason
`TIMEOUT`.
This is a result like any other: the point has a row, and a resubmitted task skips it.

### When a task fails at once

Each task keeps its temporary files on the local disk of its node, so that the shared file
system does not slow the run down.
The task tries `$WORK` if you set it, then `/local/$USER`, then `/tmp/$USER`.

If the task can use none of these, it stops and prints the name of the node to its output
file, `dcsim-bench-<job id>.out`.
A node with a broken local disk can also fail a task with an `Input/output error`.
In both cases, resubmit with the option `--exclude=<node>`.

## 6. Download and plot the results

On your own machine, in the DCSim-Bench checkout, run:

```bash
rsync -a --exclude logs/ $DAS:/var/scratch/$DAS_USER/dcsim-bench/out/ build/profiler/
./gradlew plots
```

The figures are now in `build/profiler/figures`.
The command leaves the logs on DAS-5, because no figure needs them.
Read the log of a run on the head node when you want to know why the run failed.

The CSV files contain the names of your traces.
If the names are confidential, share only the figures.

### Plot on the head node instead

The bundle also contains the plotting tool.
You can use it on the head node if the head node has Python 3.12 or newer and can reach PyPI:

```bash
cd /var/scratch/$USER/dcsim-bench
python3 -m venv ~/dcsim-bench-plots
~/dcsim-bench-plots/bin/pip install -r dcsim-bench/python/requirements.txt dcsim-bench/python/*.whl
~/dcsim-bench-plots/bin/dcsim-bench-plots out out/figures
```

## Choose grid settings that fit a node

A node in the default partition of DAS-5 has 16 cores and 64 GB of memory.
A task has its node to itself.
Two settings in the grid file should match this:

- `maxHeapMb` lists the maximum heap sizes to try, in MiB.
  The JVM also needs memory outside its heap, so keep the largest value well below 64 GB.
  A value of 48000 uses most of the memory of a node.
  A run then does not run out of heap only because the heap was set too small.
- `pointTimeoutMinutes` sets the time limit of a run.
  A value of 30 fits a job of 40 minutes.
  The remaining 10 minutes cover the start of the JVMs and the reading of the results.
