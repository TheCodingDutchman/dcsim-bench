# Run locally

This page shows how to measure the example grid on your own machine and plot the results.
It assumes that you have [set up](setup.md) the repository and that `dcsim-bench` is on your
`PATH`.

The repository contains four small public traces and a grid that uses them,
`src/main/resources/grids/public.json`.
Run every command on this page from the root of the repository.

## See what the grid contains

```bash
dcsim-bench plan --grid src/main/resources/grids/public.json --traces .
```

`plan` reads the grid and the traces. It runs no simulation.
It prints one line for each workload, then one line for each point, and then how many points
the grid has:

```text
bitbrains-small: 50 tasks, 276979 fragments, 4559244 s of simulated time
...
bitbrains-small-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m  heap 4096 MB  shipped model says 3 s and 103 MB
...
8 workload-host pairs x 2 tables x 3 maxHeapMb
48 points, 1 repeat(s) each
```

The name of a point lists its value on every axis of the grid.
The point above is the trace bitbrains-small on 16 hosts, with the default scheduler, no
failures and no checkpoints.
It writes all output tables every 5 minutes and runs under a maximum heap of 4096 MiB.
[Grid file](reference/grid.md#point-names) explains every part of the name.
The end of the line is the time and memory that OpenDC predicts for the point.

The last two lines show how many points the grid has.
The example grid has four workloads on two numbers of hosts each, which makes 8 pairs.
Each pair runs with two values of `tables` and under three values of `maxHeapMb`.
That makes 8 × 2 × 3 = 48 points.

The number of points grows fast when you add values to a grid.
Always look at this number before you measure.

The option `--traces` names the directory that the trace paths in the grid are relative to.

## Measure a few points

```bash
dcsim-bench measure --grid src/main/resources/grids/public.json --traces . \
    --out build/profiler --max-points 5
```

`measure` runs the points one after the other.
With `--max-points 5` it stops after five runs, which takes less than a minute.
For each run it prints how the run ended and how long it took:

```text
12:20:12 INFO  Measure - Running bitbrains-small-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m (repeat 1)
12:20:15 INFO  Measure - bitbrains-small-h16-mem-nofail-nockpt-i5m-all-s1.0-seed0-default-x4096m: OK after 3.0 s
...
5 row(s) written under build/profiler
```

If `build/profiler` holds results of an older version of DCSim-Bench, choose a new output
directory.
[Output files](reference/output.md#results-of-an-older-version) explains why.

## Measure the rest

Run the same command without `--max-points`:

```bash
dcsim-bench measure --grid src/main/resources/grids/public.json --traces . \
    --out build/profiler
```

`measure` skips every run that already has a result.
You can therefore stop it at any time and start it again later, and it continues where it
stopped.

Most points of the example grid take a few seconds, and a few take about two minutes.
The whole grid takes roughly a quarter of an hour.
DCSim-Bench stops a run that reaches the time limit of the grid, which is 30 minutes here, and
records it with the exit reason `TIMEOUT`.

The example grid tries three heap sizes.
A run that does not fit into its heap ends with the exit reason `OOM`.
This is a result like any other: it shows that this heap is too small for the simulation.

The Gradle task `./gradlew profile` runs this same command for you.

## Look at the results

The output directory, here `build/profiler`, now contains:

- `measurements.csv`, which has one row for each run;
- one directory for each kind of detail, such as `timeline/` for the memory use over time;
- `logs/`, which has the console output of each run.

[Output files](reference/output.md) describes every file and every column.

## Plot the results

```bash
./gradlew plots
```

This reads `build/profiler` and writes each figure to `build/profiler/figures`, as a PDF file
and as a PNG file.
A figure that has no data yet is skipped.
[Figures](reference/figures.md) describes what each figure shows.

To plot a different output directory, call the plotting tool yourself:

```bash
uv run dcsim-bench-plots <output directory> <figures directory>
```

## Measure your own traces

1. Put each trace in a directory of its own.
   A trace consists of two files, `tasks.parquet` and `fragments.parquet`.
   The column `mem_capacity` of the tasks table holds the memory of each task in MiB.
   Traces made for older versions of OpenDC hold it in kB, so convert those first.
   Otherwise each task asks for about a thousand times its memory, and OpenDC drops every task that fits no host.
2. Check that DCSim-Bench can read the traces:

    ```bash
    dcsim-bench inspect <trace directory>...
    ```

3. Write a grid file that lists your traces as its workloads.
   The easiest way is to copy the example grid and change it.
   Set the numbers of hosts and the heap sizes that suit your traces.
   [Grid file](reference/grid.md) describes the format.
4. Run `plan` as above, and check the number of points.
   Set `--traces` to the directory that your trace paths are relative to.
5. Run `measure` as above, into an output directory of its own.

If your traces are not public, keep the traces and their grid file outside this repository.

To measure traces that differ in one property at a time, let DCSim-Bench generate them.
[Synthetic workloads](reference/synthetic.md) shows how.

## Options of `measure`

| Option | Meaning |
|---|---|
| `--grid <file>` | The grid file. Required. |
| `--out <directory>` | The output directory. Required. |
| `--traces <directory>` | The directory that the trace paths in the grid are relative to. The default is the current directory. |
| `--work <directory>` | The directory for the temporary files of a run. The default is `work` in the output directory. |
| `--only <point>,<point>,...` | Measure only the points with these names. A name that the grid does not have is an error. |
| `--max-points <number>` | Stop after this many runs. |
| `--histogram` | Also record which classes fill the heap. This slows the run down, because the JVM has to count the objects in each garbage collection. |
| `--keep-recordings` | Keep the Java Flight Recorder file of each run, in `recordings` in the output directory. |

## Read kept recordings again

While a run is running, its JVM records what it does in a Java Flight Recorder file.
DCSim-Bench derives two kinds of detail files from this file: the ones in `components/` and the
ones in `histogram/`.
If you measured with `--keep-recordings`, you can write these files again without measuring
again:

```bash
dcsim-bench recordings build/profiler/recordings --out build/profiler
```

This is useful after a change to the way DCSim-Bench reads a recording.
