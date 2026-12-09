# How a run is measured

This page describes what `measure` does for each run.
You do not need it to use dcsim-bench.
It helps when you want to understand a result in detail or change the code.

The page describes a run on OpenDC 3.
[Measure OpenDC 2](../opendc2.md#how-it-works) lists what differs for a run on OpenDC 2.

## Two programs

A measurement involves two programs.

The profiler
:   The `dcsim-bench measure` command. It starts each run, watches it and writes the results.

The run
:   A separate Java virtual machine (JVM) that simulates one point and exits.

The profiler measures the run from the outside.
It reads what the operating system reports about the JVM of the run, and the files that this
JVM writes.
The only measuring inside the run is done by Java Flight Recorder, which is a part of the JVM.

## The steps

For each run, the profiler does the following.

1. It creates an empty working directory for the run and writes the file `run.json` into it.
   This file holds the scenario of the point and the path of the traces.
2. It starts the JVM of the run with the maximum heap size and the garbage collector of the
   point.
   The JVM records a Java Flight Recorder file while it runs.
3. It reads the resident memory and the CPU time of each thread of the JVM from `/proc`, five
   times per second.
4. It waits until the JVM exits.
   If the JVM is still running at the time limit, the profiler stops it.
5. It reads the files in the working directory, writes the [output files](output.md) and
   deletes the working directory.

The run does the following.

1. It reads `run.json` and checks the scenario.
2. It simulates the scenario once, on one simulation thread.
   OpenDC writes the output tables to the directory `output`.
3. It writes the time that the simulation took to `simulated.json`.
4. Just before it exits, it writes its peak memory use to `peak-memory.json`.

## The working directory

While a run is running, its working directory contains these files:

| File | Written by | Contents |
|---|---|---|
| `run.json` | The profiler | The scenario and the path of the traces. |
| `output/` | The run | The output tables of the simulation, as Parquet files. |
| `simulated.json` | The run | The time that the simulation took. Missing if the simulation did not finish. |
| `peak-memory.json` | The run | The peak memory use. Missing if the run ran out of memory or was stopped. |
| `recording.jfr` | The run | The Java Flight Recorder file. |
| `jfr/` | The run | Parts of the recording. The profiler reads them if the run was stopped before it wrote `recording.jfr`. |
| `run.log` | The run | The console output. |

The working directory is `<work>/<point>`, where `<work>` is the directory that you pass as
`--work`.
Use a local disk for it.
On a slow shared file system, the output of the run would take longer to write, and the
measured time would be too high.

## The command of a run

The profiler starts a run with a command of this form:

```text
java -Xmx<heap>m -XX:+ExitOnOutOfMemoryError [-XX:+UseSerialGC | -XX:+UseG1GC | -XX:+UseParallelGC]
    -XX:FlightRecorderOptions:repository=<dir>/jfr
    -XX:StartFlightRecording:filename=<dir>/recording.jfr,settings=profile,dumponexit=true
    -cp <the jar files of dcsim-bench> org.opendc.bench.run.RunScenarioKt <dir>/run.json
```

`<heap>` is the value of the point on the heap axis, `maxHeapMb` in the
[grid file](grid.md#the-heap).

The option `-XX:+ExitOnOutOfMemoryError` makes the JVM exit with code 3 when the heap is full.
The profiler records this as the exit reason `OOM`.

With `--histogram`, the profiler adds `jdk.ObjectCountAfterGC#enabled=true` to the recording
options.
The JVM then counts the objects on the heap after each garbage collection.

## Where each number comes from

| Source | Numbers |
|---|---|
| The exit of the JVM | The exit code, the exit reason and the time from start to exit. |
| `/proc` | The resident memory over time and the CPU time of each thread. |
| The Java Flight Recorder file | The heap use after each garbage collection, the pauses, the share of Java samples in each part of the code, and the classes on the heap. |
| `simulated.json` | The time of the simulation itself. |
| `peak-memory.json` | The peak resident memory and the peak heap use that the run reports. |
| `output/` | The size of the output. |
