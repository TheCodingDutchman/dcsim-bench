# Running dcsim-bench on DAS-5

Everything goes under one scratch directory on the head node,
`/var/scratch/$DAS_USER/dcsim-bench/`:

| Path | Content | Where it comes from |
|---|---|---|
| `dcsim-bench/` | the unpacked bundle: `bin/dcsim-bench` and its `lib/`, this directory under `das5/`, the public grid under `grids/`, the plotting wheel and its pinned requirements under `python/` | `./gradlew das5Bundle` in the dcsim-bench checkout writes `build/distributions/dcsim-bench-das5.tar`, about 54 MB, with no trace and no credential in it |
| `traces/<name>/{tasks,fragments}.parquet` | the proprietary traces the grid names, under the same `traces/` prefix as in the OpenDC checkout | the OpenDC checkout's gitignored `traces/`, about 330 MB for the five the grid names |
| `grid.json` | the grid, naming traces by paths relative to the scratch directory | the OpenDC checkout's `traces/profiler-grid.json`, listed with `plan` before upload |
| `out/` | `rows/` (one file per run), `measurements.csv` (their merge), `timeline/`, `cpu/`, `components/`, `histogram/`, `logs/` | produced by the jobs |

The commands, run from the dcsim-bench checkout's root with `OPENDC` set to the OpenDC checkout,
whose root the grid's trace paths are relative to. Add the jump-host options you normally use to
reach `fs0`.

```
./gradlew das5Bundle
DAS=$DAS_USER@fs0.das5.cs.vu.nl
ssh $DAS mkdir -p /var/scratch/$DAS_USER/dcsim-bench/out
scp build/distributions/dcsim-bench-das5.tar $DAS:/var/scratch/$DAS_USER/dcsim-bench/
(cd "$OPENDC" && rsync -aR traces/solvinity/bitbrains-full traces/borg_day traces/surf traces/borg_week traces/marconi $DAS:/var/scratch/$DAS_USER/dcsim-bench/)
scp "$OPENDC/traces/profiler-grid.json" $DAS:/var/scratch/$DAS_USER/dcsim-bench/grid.json
```

## What is executed

On the head node, only unpacking and listing:

```
cd /var/scratch/$DAS_USER/dcsim-bench
tar xf dcsim-bench-das5.tar
module load java/jdk-21
dcsim-bench/bin/dcsim-bench plan --grid grid.json --traces .
```

`plan` reads parquet footers and prints every point with the heap it will get and what the
shipped model predicts. It runs no simulation. Its last line, `<N> points, 1 repeat(s) each`,
gives the number of points `<N>` the array below runs.

On compute nodes, through SLURM, one array task per point and four at a time, each on a node of
its own, keeping each run's recording and counting objects after collections:

```
export BENCH_HOME=/var/scratch/$DAS_USER/dcsim-bench/dcsim-bench
export GRID=/var/scratch/$DAS_USER/dcsim-bench/grid.json
export TRACES=/var/scratch/$DAS_USER/dcsim-bench
export OUT=/var/scratch/$DAS_USER/dcsim-bench/out
KEEP_RECORDINGS=1 HISTOGRAM=1 sbatch --time=00:40:00 --array=1-<N>%4 $BENCH_HOME/das5/profile.sbatch
```

Each task reserves one node for at most 40 minutes and runs three JVMs in turn: `plan`, to find
its point; `measure`, the profiler; and under it exactly one run, the JVM it measures. DAS-5
accepts 40 minutes outside working hours (20:00 to 08:00) only; its daytime ceiling is 15
minutes, in which case the grid's `pointTimeoutMinutes` has to come down to 12, since a job SLURM
cancels writes no row.

```
java -Xmx<heap>m -XX:+ExitOnOutOfMemoryError [-XX:+UseSerialGC|-XX:+UseG1GC] \
  -XX:FlightRecorderOptions:repository=<work>/<point>/jfr \
  -XX:StartFlightRecording:filename=<work>/<point>/recording.jfr,settings=profile,dumponexit=true[,jdk.ObjectCountAfterGC#enabled=true] \
  -cp <the bundle's lib jars> org.opendc.bench.run.RunScenarioKt <work>/<point>/run.json
```

where the bracketed recording option comes with `HISTOGRAM=1`, and `run.json` holds the point's
scenario and the traces root, under which the scenario names its trace, so the run reads the
trace's two parquet files in place from scratch. `<work>` is
node-local: `dcsim-bench-<job id>` under `WORK` if set, else under `/local/$USER`, else under
`/tmp/$USER`, so the run's parquet output and its recording never touch the shared file system
while the clock runs. A node where none of those can be created
ends the task with its hostname in the output, to be excluded with `sbatch --exclude=<node>`. The
script removes the directory when the task ends, and the profiler removes the point's directory
as soon as it has read the run, even after a kill. The profiler itself only reads `/proc` of the
run and the files it leaves. No network is used.

A point that runs past `pointTimeoutMinutes` (30 in the grid) is killed and recorded as
`TIMEOUT`, which is itself a finding: the shipped model predicts over five hours for
`borg_week` at 500 hosts. Each run writes its row as a file of its own under `out/rows/`, so
four tasks never write the same file, and `out/measurements.csv` is rebuilt from those files
whenever a task ends. A task whose point has its row already exits within a minute, having run
nothing, so the same `sbatch` line is resubmitted as it stands until `plan` and `rows/` agree;
the rows, recordings and point files already there are kept:

```
squeue -u $DAS_USER
ls out/rows | wc -l
```

## Sizing the grid for a DAS-5 node

A `defq` node has 16 cores and 64 GB, and a task holds its node exclusively, so the run shares it
with the profiler alone and sees all 16 cores. The grid sets `measureHeapMb` to 48000 so a
measurement point never runs out of heap on its own, and `pointTimeoutMinutes` to 30 so one point
fits a 40-minute night reservation with time to spare for the JVMs' startup and for reading the
recording afterwards. A node with a broken local disk fails its task at once with an
`Input/output error` on `mkdir`; resubmit with that node excluded.

## Bringing the results back

From the dcsim-bench checkout's root:

```
rsync -a --exclude logs/ $DAS:/var/scratch/$DAS_USER/dcsim-bench/out/ build/profiler/
./gradlew plots
```

No figure reads `logs/`; a point's log is for finding out why it failed or was killed, and is
read on the head node when that happens.

Plotting in the checkout is the default path: the measurements are small text files and `plots`
needs only `uv`. The bundle also carries the plotting wheel for a head node with Python 3.12 or
newer and access to PyPI:

```
python3 -m venv ~/dcsim-bench-plots
~/dcsim-bench-plots/bin/pip install -r dcsim-bench/python/requirements.txt dcsim-bench/python/*.whl
~/dcsim-bench-plots/bin/dcsim-bench-plots out out/figures
```

The CSV names the traces; afterwards only aggregates and figures leave the machine they were
plotted on.
