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
It prints one line for each trace, then one line for each point, then the number of points:

```text
bitbrains-small: 50 tasks, 276979 fragments, 4559244 s of simulated time
...
bitbrains-small-h8-i5m-all-s1.0-default-measure  heap 8192 MB  shipped model says 3 s and 103 MB
...
54 points, 1 repeat(s) each
```

The name of a point lists its settings.
The point above is the trace bitbrains-small on 8 hosts, with all output tables written every
5 minutes.
[Grid file](reference/grid.md) explains every part of the name.
The end of the line is the time and memory that OpenDC predicts for the point.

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
12:20:12 INFO  Measure - Running bitbrains-small-h8-i5m-all-s1.0-default-measure (repeat 1)
12:20:15 INFO  Measure - bitbrains-small-h8-i5m-all-s1.0-default-measure: OK after 3.0 s
...
5 row(s) written under build/profiler
```

## Measure the rest

Run the same command without `--max-points`:

```bash
dcsim-bench measure --grid src/main/resources/grids/public.json --traces . \
    --out build/profiler
```

`measure` skips every run that already has a result.
You can therefore stop it at any time and start it again later, and it continues where it
stopped.

Most points of the example grid take a few seconds, but some take several minutes.
dcsim-bench stops a run that reaches the time limit of the grid, which is 30 minutes here, and
records it with the exit reason `TIMEOUT`.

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
2. Check that dcsim-bench can read the traces:

    ```bash
    dcsim-bench inspect <trace directory>...
    ```

3. Write a grid file that names the traces.
   The easiest way is to copy the example grid and change it.
   [Grid file](reference/grid.md) describes the format.
4. Run `plan` and then `measure` as above.
   Set `--traces` to the directory that your trace paths are relative to.

If your traces are not public, keep the traces and their grid file outside this repository.

## Options of `measure`

| Option | Meaning |
|---|---|
| `--grid <file>` | The grid file. Required. |
| `--out <directory>` | The output directory. Required. |
| `--traces <directory>` | The directory that the trace paths in the grid are relative to. The default is the current directory. |
| `--work <directory>` | The directory for the temporary files of a run. The default is `work` in the output directory. |
| `--only <point>,<point>,...` | Measure only the points with these names. |
| `--max-points <number>` | Stop after this many runs. |
| `--histogram` | Also record which classes fill the heap. This slows the run down, because the JVM has to count the objects in each garbage collection. |
| `--keep-recordings` | Keep the Java Flight Recorder file of each run, in `recordings` in the output directory. |

## Read kept recordings again

While a run is running, its JVM records what it does in a Java Flight Recorder file.
dcsim-bench derives two kinds of detail files from this file: the ones in `components/` and the
ones in `histogram/`.
If you measured with `--keep-recordings`, you can write these files again without measuring
again:

```bash
dcsim-bench recordings build/profiler/recordings --out build/profiler
```

This is useful after a change to the way dcsim-bench reads a recording.
