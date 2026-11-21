# dcsim-bench

dcsim-bench measures how much time and memory an [OpenDC](https://opendc.org) simulation needs.

You list the workload traces and the settings you want to measure in a file.
dcsim-bench runs each combination as a simulation of its own and records what that simulation
cost.

## What it records

For every simulation, dcsim-bench records:

- how the simulation ended, and how long it took;
- the CPU time it used, split into simulating, writing output, garbage collection and
  compilation;
- its memory use over time;
- the size of the output it wrote;
- the time and memory that OpenDC predicted for it.

The results are CSV files.
A plotting tool turns them into figures, such as the measured memory against the predicted memory.

## Three terms

This documentation uses three terms throughout.

Grid
:   A JSON file that names the traces and the settings to measure.

Point
:   One trace with one value for every setting.

Run
:   One simulation of a point.

## How it works

Each run happens in a Java virtual machine (JVM) of its own.
Nothing else runs in that JVM, so everything dcsim-bench measures belongs to that one simulation.
dcsim-bench watches the JVM from the outside and reads the files that the JVM leaves behind.

A grid does not combine every setting with every other setting.
For each trace it has a *base point* that uses the default settings.
Every other point changes one setting of the base point.
This keeps the number of runs small and shows the effect of each setting on its own.

## Where to go next

1. [Set up](setup.md) the repository.
2. [Run locally](run-locally.md) on the example traces.
3. [Run on DAS-5](das5.md) when a trace needs more memory or time than your machine has.
