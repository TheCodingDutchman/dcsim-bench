# Run on an OpenDC server

This page shows how to run every point of a grid on an OpenDC server, the web module of
OpenDC, instead of on your own machine.
The server estimates how much memory and time each run needs.
It packs runs into *executions*, which are launcher processes, and retries a run that runs out of
memory or time.
The command `experiments dispatch` sends the grid to the server and writes down each of these
decisions, so that you can see how well the estimator and the packing did.

`dispatch` measures nothing itself.
The times and memory it records are what the server planned and what happened to each attempt.

## Before you start

You need:

- an OpenDC server that you can reach over HTTP;
- a personal access token for an account on it, unless the server signs nobody in;
- an administrator account, if you want the executions and the capacity of the platform.
  An account that is not an administrator still gets every run and attempt.

To try `dispatch` on your own machine, start a development server from a checkout of OpenDC.
It signs nobody in and makes every request an administrator:

```bash
./gradlew :opendc-web:opendc-web-server:quarkusDev    # in the OpenDC checkout; http://localhost:8080
```

## How a grid becomes experiments

The server runs *experiments*.
An experiment is a product of values, like a grid, but with fewer axes.
`dispatch` therefore cuts the grid into experiments:

- Each workload entry becomes one experiment for each block of consecutive seeds.
  Seeds 0, 1, 2 and 5 make two blocks: 0–2 and 5.
- The heap and the collector are left out.
  The server chooses the JVM of a run and its heap itself, so points that differ only in these two
  axes are one run.
- Each repeat is an experiment of its own.
- A server takes at most 10,000 runs in one experiment.
  A larger entry is split between its traces, into parts.

An experiment is named after its entry, its seeds, its part and its repeat, such as
`mix seeds 0-1` or `mix seeds 0-1 part 2 of 3 repeat 2`.
`dispatch` finds the experiments of a grid again by these names.

## Check the plan

`--dry-run` lists the experiments and sends nothing:

```bash
dcsim-bench experiments dispatch --grid grid.json --traces . \
    --api-url http://localhost:8080 --project stress-1 --out build/dispatch --dry-run
```

```text
bb seeds 0-1: 4 runs of 1 trace(s)
mix seeds 0-1: 8 runs of 4 trace(s)
2 experiment(s) with 12 runs
```

## Dispatch

Run the same command without `--dry-run`:

```bash
OPENDC_TOKEN=odc_pat_... dcsim-bench experiments dispatch --grid grid.json --traces . \
    --api-url https://opendc.example.org --project stress-1 --out build/dispatch
```

`dispatch` works in four steps.

1. It uploads each trace to your library on the server.
   A synthetic trace is generated under `--work` first and removed after its upload.
   A trace is named after its files and a digest of their content, such as
   `bitbrains-small-863b8f1f897a`.
   A stored trace that your library holds already is used as it is and not sent again.
   The two loaders of a trace share one upload.
2. It creates every experiment as a draft, and then submits all of them, one straight after the
   other.
   All runs therefore reach the queue of the server together.
3. It asks the server how the experiments stand, every `--poll-seconds`, until each has ended.
   An administrator's dispatch also samples the capacity of the platform each time.
4. It reads every attempt at every run, and every execution, and writes the files below.

At the end it prints a summary:

```text
2 experiment(s): 1 failed, 1 refused
2 run(s): 2 failed
6 attempt(s): 6 oom
0 of 2 run(s) succeeded at their first attempt
```

The server refuses an experiment that it cannot run, for example one with a run that needs more
memory than any execution may get.
`dispatch` then deletes the draft, writes the reasons of the server to `experiments.csv`, and
runs the other experiments.

## Stop and resume

Stopping `dispatch` leaves its experiments running on the server.
Run the same command with the same `--project` and `--out` again to resume.
`dispatch` follows the experiments that the project holds already and creates only the missing
ones.
It deletes a draft that a stopped dispatch left behind, and creates it again.

A project holds one campaign.
Use a new project for a new campaign, such as a run after a change to the estimator.
`dispatch` stops with an error when the project holds an experiment of the same name that runs
other points.

## Options

| Option | Meaning |
|---|---|
| `--grid` | The grid file. |
| `--traces` | The directory that the trace paths in the grid are relative to. |
| `--api-url` | The address of the server. |
| `--token` | A personal access token. The default is the variable `OPENDC_TOKEN`. |
| `--project` | The project to run in. It is created if your account has none of this name. |
| `--out` | The directory for the output files. |
| `--work` | Where synthetic traces are generated. The default is `<out>/work`. |
| `--poll-seconds` | The time between two questions to the server. The default is 5. |
| `--max-experiments` | Dispatch only the first experiments of the plan, for a smoke test. |
| `--dry-run` | List the experiments and send nothing. |

## Output files

Memory sizes are in MiB, times in seconds, and timestamps in UTC.
A cell is empty when the server did not tell the value.

### `experiments.csv`

One row for each experiment of the plan.

| Column | Meaning |
|---|---|
| `experiment` | The name of the experiment. |
| `experiment_id` | Its id on the server. Empty for a refused experiment. |
| `state` | `succeeded`, `partial`, `failed`, `cancelled`, `refused` or `deleted`. |
| `runs` | The number of runs. |
| `estimated_simulation_s` | The CPU time that the server expects all runs to take. |
| `submitted_at` | When the experiment was submitted. |
| `note` | The reasons of the server for a refusal. |

### `attempts.csv`

One row for each attempt at each run.
A run that was never attempted has one row with an empty `attempt`.

| Column | Meaning |
|---|---|
| `point` | The name of the point without its collector and heap, such as `bb-h8-mem-nofail-nockpt-i5m-all-s1.0-seed0`. |
| `experiment`, `scenario` | The experiment, and the index of the run's scenario in it. |
| `seed` … `sample_fraction` | The values of the point, as in [`measurements.csv`](reference/output.md#the-point). |
| `run_state` | How the run ended: `succeeded`, `failed` or `cancelled`. |
| `attempt` | The number of the attempt, starting at 1. |
| `execution_id` | The execution that carried the attempt. |
| `outcome` | `succeeded`, `failed`, `cancelled`, or `carried` for an attempt that had not ended. |
| `reason`, `message` | Why a failed attempt failed, such as `oom` or `timeout`. |
| `estimated_peak_memory_mb` | The memory estimate that the attempt was packed by. A retry after `oom` has a larger one. |
| `estimated_s` | The time estimate of the attempt. |

The last two columns need an administrator.
To compare an estimate with what a run needs, join `point` to the points of a
`find-min-memory` search, whose names add the collector and the heap.

### `executions.csv`

One row for each execution that carried an attempt. Only for an administrator.

| Column | Meaning |
|---|---|
| `execution_id`, `experiment` | The execution and its experiment. |
| `attempt` | 1 for a first attempt, higher for a retry. |
| `cores` | The number of runs that it simulated at once, one core each. |
| `memory_request_mb` | The memory that the platform reserved, the JVM included. |
| `time_limit_s` | The time after which the platform would stop it. |
| `units` | The number of runs that it carried. |
| `estimated_makespan_s` | The longest time estimate among its runs. |
| `created_at` | When the server packed it. |
| `started_at` | When the platform started it. |
| `settled_at` | When the server recorded its end. |
| `state`, `reason`, `message` | How it ended. |

### `capacity.csv`

One row each time `dispatch` asked the server how the experiments stand. Only for an
administrator.
The columns hold the cores and the memory of the platform, how much of them the executions of
the server held, the shape of one execution (`slot_cores`, `slot_memory_mb`), and how many
executions of every user were queued, submitted or running.
A resumed dispatch appends to this file.

### `traces.json` and `execution-starts.json`

`traces.json` maps each trace of the grid to its name in your library.
`execution-starts.json` keeps the start times that `dispatch` has seen.
A resumed dispatch reads both.
Delete `traces.json` to make `dispatch` read the traces and compute their digests again.

## Limits

- The server reports when an execution started only while the execution runs.
  `dispatch` sees it only if it asks during that time, so `started_at` is empty for an execution
  shorter than `--poll-seconds`.
  The time between `created_at` and `settled_at` is always there.
- `created_at`, `started_at` and `settled_at` come from the clock of the server, and the `time`
  of `capacity.csv` from the clock of the machine that runs `dispatch`.
- `dispatch` does not test the heap and collector axes, since the server chooses both.
- A synthetic trace is found again only through `traces.json`, so a dispatch into a new output
  directory uploads it again under another name.
  The files of a generated trace hold the same rows on every run, but their bytes differ between
  runs: the Parquet library writes part of the footer in an order that changes from one JVM to the
  next.
- The token is sent only to the server.
  An upload to object storage goes to a signed URL, which carries its own permission.
