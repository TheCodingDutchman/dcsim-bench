# dcsim-bench

dcsim-bench measures how much time and memory an [OpenDC](https://opendc.org) simulation needs.

You list the workload traces and the values to try for each setting in a file.
dcsim-bench runs every combination as a simulation of its own and records what that simulation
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
:   A JSON file that lists the values to try on each axis.
    An axis is one thing that can differ between two simulations, such as the trace, the number
    of hosts, the scheduler or the maximum heap size.

Point
:   One value for every axis.

Run
:   One simulation of a point.

## How it works

Each run happens in a Java virtual machine (JVM) of its own.
Nothing else runs in that JVM, so everything dcsim-bench measures belongs to that one simulation.
dcsim-bench watches the JVM from the outside and reads the files that the JVM leaves behind.

The axes of a grid are independent of each other.
dcsim-bench combines every value on one axis with every value on the other axes.
An OpenDC experiment combines its topologies, workloads, policies and failure models in the
same way.
The number of points therefore grows fast when you add values.
The `plan` command shows the number before anything runs.

## Where to go next

1. [Set up](setup.md) the repository.
2. [Run locally](run-locally.md) on the example traces.
3. [Run on DAS-5](das5.md) when a trace needs more memory or time than your machine has.
4. [Run on an OpenDC server](dispatch.md) to test how the server estimates, packs and retries the runs of a grid.
5. [Measure OpenDC 2](opendc2.md), the release of OpenDC before the current one, on the same grid.
6. Generate [synthetic workloads](reference/synthetic.md) to vary one property of a trace at a time.
