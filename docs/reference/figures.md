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
| `fit` | The measured memory and time against the predicted memory and time. A run on the diagonal was predicted exactly. The grey band marks a factor of two. |
| `headroom` | The share of the predicted memory that a trace did not use. A bar below zero is a trace that needed more memory than predicted. |
| `sampling` | The memory and time of a run on a part of the trace, relative to a run on the whole trace. |
| `export` | The time and the output size for each export setting, from no export to all tables every minute. |
| `throughput` | The simulated days and the fragments that a run handles in one second, with and without export. |
| `topology` | The time of a run for each number of hosts. |
| `footprint` | The resident memory of a run divided by its heap use, for each garbage collector. |
| `timeline` | The resident memory and the heap use over the time of one run, for each trace. |
| `composition` | The kinds of objects that fill the heap, for each trace. This figure needs runs that were measured with `--histogram`. |

A figure that has no data is skipped.

## Which runs a figure uses

Most figures compare the base point of a trace with the points that change one setting.
The [grid file](grid.md#points) page explains base points.

Some runs do not finish: dcsim-bench stops a run at the time limit, and a run can fail.
The figures handle such runs as follows:

- `fit`, `export` and `topology` draw a run that was stopped at the time limit as a hollow mark
  at the limit.
  The real value lies somewhere beyond the mark.
- `timeline` and `composition` show what the base run of a trace recorded, even if that run did
  not finish.
  `timeline` then adds "(killed)" to the name of the trace.
- Apart from that, the figures use finished runs only.
  `cores` and `sampling` need the base run of a trace, so they leave out a trace whose base run
  did not finish.

## Axes

Most axes are linear with evenly spaced ticks.
`fit` and `throughput` use logarithmic axes with one label for each power of ten, because their
values differ by orders of magnitude.

## Add or change a figure

The plotting tool is the Python package in `src/main/python/dcsim_bench_plots`.
Each figure is one module in its `figures` directory.
A module has two parts:

- a function that computes exactly the numbers that the figure draws, as a table;
- a `render` function that draws that table.

The tests in `src/test/python` check the first part of each figure.
To add a figure, add a module and list it in `figures/__init__.py`.
