# Figures

The plotting tool reads an [output directory](output.md) and draws one figure for each question
below.
It writes every figure as a PDF file and as a PNG file.

To draw the figures, run `./gradlew plots`, as described in
[Run locally](../run-locally.md#plot-the-results).

## The figures

| Figure | What it shows |
|---|---|
| `cores` | The number of cores that a run keeps busy, split into simulation, output writing, garbage collection and compilation. |
| `components` | Where the Java code of a run spends its time: loading the trace, simulating, collecting metrics or writing tables. Each trace appears with all tables and with no tables. |
| `fit` | The predicted memory and time divided by the measured ones, with one row for each trace and number of hosts. A mark at 1 was predicted exactly. The grey band marks a factor of two. |
| `headroom` | The share of the predicted memory that a trace did not use. A bar below zero is a trace that needed more memory than predicted. |
| `sampling` | The memory and time of a run on a part of the trace, relative to a run on the whole trace. |
| `export` | The time and the output size for each export setting, from no export to all tables every minute. |
| `throughput` | The simulated days and the fragments that a run handles in one second, with and without export. |
| `topology` | The time of a run for each number of hosts. |
| `failures` | The time of a run under each failure model, divided by its time under the failure model of the reference point. Each trace and number of hosts is a row, and each failure model is a column. Blue is faster and orange is slower. |
| `footprint` | The resident memory of a run divided by its heap use, for each garbage collector that the grid names. |
| `heap` | The garbage collection pause time and the wall time of a run for each maximum heap size, for each trace. |
| `heap-matrix` | The wall time along the heap axis, with one row for each trace and number of hosts. A cell shows how much slower or faster the runs under that heap are than the same settings under all heaps, or why the runs failed. Two columns beside the rows give the median wall time of the row and its slowest run. |
| `memory` | The peak resident memory and the peak heap after garbage collection for each maximum heap size, for each trace. A dashed line marks where the memory equals the maximum heap. |
| `minimum` | The searches for the smallest heap, with one row for each trace and number of hosts: the heaps that they tried, the minimums that they logged, and the prediction that they started from. |
| `slowdown` | What a heap close to the minimum costs: the wall time and the CPU time against the heap, as a multiple of the smallest heap that finished. Both times are divided by those of the run under the largest heap of the same search. |
| `timeline` | The resident memory and the heap use over the time of one run, for each trace. |
| `composition` | The kinds of objects that fill the heap, for each trace. This figure needs runs that were measured with `--histogram`. |

A figure that has no data is skipped.

## Which runs a figure uses

A grid can have many [points](grid.md#points) for one trace.
A figure does not draw all of them.

Most figures start from the [reference point](grid.md#the-reference-point) of each trace.
Among the points of a trace, it is the one with the first value on every axis other than the
heap, and with the largest heap.

A figure about one axis of the grid adds the points that differ from the reference point on
that axis only.
All other points of the grid stay out of the figure.

| Figures | Runs |
|---|---|
| `cores`, `timeline`, `composition` | The reference point of each trace. |
| `components`, `throughput` | The reference point, and the same point with other output tables. Only the runs with all tables or with no tables are drawn. |
| `sampling` | The reference point, and the same point with other sample fractions. |
| `export` | The reference point, and the same point with other export intervals or other output tables. |
| `topology` | The reference point, and the same point with other numbers of hosts. |
| `footprint` | The reference point, and the same point with other garbage collectors. A run with the collector `DEFAULT` is not drawn, because the JVM then chooses one of the others. |
| `heap` | The reference point, and the same point with other heap sizes. |
| `heap-matrix` | Every point whose other settings were measured with two heap sizes or more. A cell gathers the points of one trace, one number of hosts and one heap size. |
| `failures` | Every finished run. Two runs are compared when only their failure model differs. A cell is the median over the heap sizes and over every setting other than the output tables. |
| `memory` | Every finished run of a trace that was measured with two heap sizes or more. The line is the median of the runs with one heap size, and the band spans their range. |
| `minimum`, `slowdown` | The runs of the searches for the smallest heap. A row or a line gathers the searches of one trace and one number of hosts. |
| `fit` | Every run on a whole trace. A mark is one combination of the settings other than the heap. |
| `headroom` | The runs with the `SERIAL` collector and the largest heap of their trace. |

If an axis has one value in the grid, a figure about that axis has nothing to compare:

- `sampling` and `heap` are skipped.
- The other figures about an axis show only the reference point of each trace.
- A figure that does not draw the reference point is skipped too.
  An example is `footprint` in a grid that leaves out `collectors`: the reference point then
  has the collector `DEFAULT`.

A grid with many traces and one value on every other axis still gets the figures that compare
traces.

## Runs that did not finish

Some runs do not finish: dcsim-bench stops a run at the time limit, and a run can fail.
The figures handle such runs as follows:

- `export`, `topology` and `heap` draw a run that was stopped at the time limit as a hollow
  mark at the limit.
  The real value lies somewhere beyond the mark.
- `fit` draws a hollow triangle for a combination of settings whose runs were all stopped at the
  time limit.
  The real ratio is lower than the mark.
- `heap` also marks a run that ran out of memory.
- `heap-matrix` writes why the runs of a cell failed.
  A cell where only some of the runs finished shows how many did.
- `timeline` and `composition` show what the run of the reference point recorded, even if that
  run did not finish.
  `timeline` then adds "(killed)" to the name of the trace.
- Apart from that, the figures use finished runs only.
  `cores` and `sampling` need the run of the reference point, so they leave out a trace whose
  reference point did not finish.

## Scales

Most scales are linear with evenly spaced ticks.
`fit` and `throughput` use logarithmic scales with one label for each power of ten, because their
values differ by orders of magnitude.
A panel of `fit` whose ratios stay within two powers of ten has a label at each doubling instead.
`heap`, `memory` and `minimum` space heap sizes logarithmically, with labels at powers of two.
The colours of `failures` are logarithmic too: half the time is as far from white as twice the
time.

## Results of a search for the smallest heap

The experiment `find-min-memory` searches for the smallest heap with which each point still
finishes.
It starts at the predicted heap, and halves the distance between the largest heap that failed
and the smallest heap that finished.
When the two are closer than the tolerance of the search, it logs their middle as the minimum.
The tolerance is 64 MiB, or less with the option `--tolerance-mb`.

The results hold only the runs, not the logged minimum.
The figures therefore repeat the search with the outcome of each run, and arrive at the same
minimum as the log.
A search that cannot be repeated from the runs, for example because one run is missing, is not
drawn.

`minimum` and `slowdown` draw only searches, so they are skipped for a grid.
`heap-matrix` is skipped for the results of a search, because the heap sizes of a search are its
steps, not an axis.
`memory` draws both.
For a search, it adds the logged minimum of each trace as a dotted line.

A grid of searches can have many searches for one trace and number of hosts, for example one for
each failure model.
`minimum` and `slowdown` gather them:

- A row of `minimum` marks every heap that one of its searches tried.
  A black bar spans the minimums that the searches logged, from the lowest to the highest.
  If all searches logged the same minimum, the bar is a single mark.
- A line of `slowdown` is the median over the searches.
  A trace is drawn in colour if a heap close to the minimum makes it at least 1.2 times slower.
  Its band holds the middle 80% of its searches.
  All other traces are grey.

For memory, `fit` compares the prediction with the smallest heap under which a run of the search
finished.
For a grid, it uses the peak heap after garbage collection instead, from the run with the
smallest heap of each combination of settings.
With a larger heap, this peak also holds garbage that no collection has removed yet.

## Many traces and many settings

Several figures have one row for each trace and number of hosts, whatever the other settings
are: `fit`, `failures`, `heap-matrix` and `minimum`.
They stay the same size when a grid gets more failure models, output tables or heap sizes.

The palette has six colours.
A figure that draws more than six traces as lines, such as `memory` and `heap`, gives the
seventh trace the first colour again, with a square marker instead of a round one.

## Failure models

The results hold the name that the grid gives to a failure model, not its spec.
`failures` orders the failure models by how often they fail, from the rarest failures to the most
frequent.
It can do this for a failure model that has the name of an OpenDC prefab, such as `G5k06Exp`.
The label of such a model also shows its mean time between two failures, in hours.
A failure model with any other name comes after the prefabs.

`failures` has one panel for each value of the `tables` axis, because the output tables change
what a failure costs.
A grid with one failure model has nothing to compare, so `failures` is skipped.

## Add or change a figure

The plotting tool is the Python package in `src/main/python/dcsim_bench_plots`.
Each figure is one module in its `figures` directory.
A module has two parts:

- a function that computes exactly the numbers that the figure draws, as a table;
- a `render` function that draws that table.

The tests in `src/test/python` check the first part of each figure.
To add a figure, add a module and list it in `figures/__init__.py`.
