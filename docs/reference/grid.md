# Grid file

A grid file tells dcsim-bench what to measure.
It is a JSON file that lists traces and the settings to try on each trace.

## Example

This is the example grid of the repository, `src/main/resources/grids/public.json`, shortened
to one trace:

```json
{
  "traces": [
    {
      "name": "bitbrains-small",
      "path": "src/test/resources/traces/bitbrains-small",
      "hosts": [8, 32, 128]
    }
  ],
  "measureHeapMb": 8192,
  "pointTimeoutMinutes": 30
}
```

Only `traces` is required.
Every other key has a default value.

## Traces

Each entry of `traces` describes one trace.

| Key | Meaning |
|---|---|
| `name` | A short name for the trace. It appears in the point names and in the results. |
| `path` | The directory that holds `tasks.parquet` and `fragments.parquet`, relative to the directory you pass as `--traces`. The path must not contain a space, a `%` or a drive letter. |
| `hosts` | The numbers of hosts to simulate the trace on. The first number is the one that the base point uses. |
| `efficient` | Set this to `true` to load the trace with the efficient trace loader of OpenDC. The tasks table must then have the column `num_fragments`. The default is `false`. |

## Points

dcsim-bench turns the grid into *points*.
A point is one trace with one value for every setting.

For each trace, the grid has one *base point*.
The base point uses the first number of `hosts` and the base value of every other setting.
Each remaining point changes one setting of the base point and keeps the others.

The table lists the settings.
A grid key holds the values to try for a setting, in addition to its base value.

| Setting | Grid key | Base value | Default values to try |
|---|---|---|---|
| Number of hosts | `hosts` of the trace | The first number | The other numbers |
| Minutes between two exports | `exportIntervalMinutes` | 5 | 1, 5, 30 |
| Output tables to write | `tables` | `ALL` | `HOST_ONLY`, `NONE` |
| Fraction of the trace to simulate | `sampleFractions` | 1.0 | 0.5, 0.1 |
| Garbage collector | `collectors` | `DEFAULT` | `SERIAL`, `G1` |
| Heap size | `heapFactors` | The value of `measureHeapMb` | The predicted memory times 1.0, 1.5 and 2.0 |

An *export* is the moment at which OpenDC writes the metrics of the simulation to its output
tables.

A value that equals the base value adds no point.
To skip a setting, give its key an empty list, as in `"sampleFractions": []`.

The possible values of `tables` are `ALL`, `HOST_ONLY` and `NONE`.
The possible values of `collectors` are `DEFAULT`, `SERIAL`, `G1` and `PARALLEL`.
With `DEFAULT`, the JVM chooses the garbage collector.

## Heap size

The heap size of a run depends on its point.

Most points use the heap size in `measureHeapMb`, which is 16384 MiB by default.
Choose a value that is large enough for every trace.
These points then show how much memory a simulation needs when it has enough.

A point from `heapFactors` uses the memory that OpenDC predicts for it, multiplied by the factor.
Its heap is never smaller than 64 MiB.
These points show whether a simulation fits into the predicted memory.
A run that does not fit ends with the exit reason `OOM`.

## Other keys

| Key | Meaning | Default |
|---|---|---|
| `pointTimeoutMinutes` | The time limit of a run, in minutes. dcsim-bench stops a run that takes longer and records the exit reason `TIMEOUT`. | 30 |
| `repeats` | The number of runs of each point. | 1 |

dcsim-bench rejects a grid file that contains a key it does not know.

## Point names

The name of a point lists its settings, separated by hyphens.
The example is the name of a base point:

```text
bitbrains-small-h8-i5m-all-s1.0-default-measure
```

| Part | Meaning |
|---|---|
| `bitbrains-small` | The name of the trace. |
| `h8` | 8 hosts. |
| `i5m` | An export every 5 minutes. |
| `all` | All output tables. |
| `s1.0` | The whole trace. |
| `default` | The garbage collector that the JVM chooses. |
| `measure` | The heap size from `measureHeapMb`. A point from `heapFactors` has its factor here instead, such as `f1.5`. |

The names of the files of a run start with the point name, followed by the number of the run:
`bitbrains-small-h8-i5m-all-s1.0-default-measure-1`.

## The simulated datacenter

Every point simulates the same kind of datacenter, so that only the settings above differ:

- one cluster of identical hosts;
- 16 cores of 2 GHz and 128 GiB of memory in each host;
- the default scheduler of OpenDC;
- one simulation, with seed 0.
