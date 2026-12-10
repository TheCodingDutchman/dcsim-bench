<a href="https://opendc.org/">
    <img src="docs/assets/logo.svg" alt="OpenDC logo" title="OpenDC" align="right" height="100" />
</a>

# dcsim-bench

Measure the time and memory that an OpenDC simulation needs.

[![Documentation](https://img.shields.io/badge/docs-online-0066cc.svg?logo=readthedocs&logoColor=white)](https://thecodingdutchman.github.io/bench-opendc/)
[![MIT License](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE.txt)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00.svg?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Kotlin 2.3](https://img.shields.io/badge/Kotlin-2.3-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Python 3.12+](https://img.shields.io/badge/Python-3.12+-3776AB.svg?logo=python&logoColor=white)](https://www.python.org/)

-----

dcsim-bench is a profiler for [OpenDC](https://opendc.org), the open-source datacenter simulator.
You give it workload traces and the simulation settings that you want to compare.
It runs each combination as a simulation of its own and records how much time, CPU and memory
that simulation used.
A plotting tool turns the results into figures.

## Documentation

The documentation is at <https://thecodingdutchman.github.io/bench-opendc/>.

* [Set up](https://thecodingdutchman.github.io/bench-opendc/setup/) the repository.
* [Run locally](https://thecodingdutchman.github.io/bench-opendc/run-locally/) on the example traces.
* [Run on DAS-5](https://thecodingdutchman.github.io/bench-opendc/das5/) for large traces.
* [Run on an OpenDC server](https://thecodingdutchman.github.io/bench-opendc/dispatch/) to test how the server sizes and packs runs.
* [Measure OpenDC 2](https://thecodingdutchman.github.io/bench-opendc/opendc2/), the release of OpenDC before the current one, on the same grid.
* Reference for the
  [grid file](https://thecodingdutchman.github.io/bench-opendc/reference/grid/),
  the [synthetic workloads](https://thecodingdutchman.github.io/bench-opendc/reference/synthetic/) that vary one property at a time,
  the [output files](https://thecodingdutchman.github.io/bench-opendc/reference/output/) and
  the [figures](https://thecodingdutchman.github.io/bench-opendc/reference/figures/).

The pages are the Markdown files in [`docs/`](docs/index.md).

## Quick start

You need Linux, JDK 21, [uv](https://docs.astral.sh/uv/), a checkout of OpenDC and a checkout of OpenDC 2.
The [devcontainer](https://thecodingdutchman.github.io/bench-opendc/setup/#use-the-devcontainer-instead)
has all of them and publishes both for you, so in it you can skip the first step.

First publish the OpenDC SDK and OpenDC 2 to your local Maven repository.
In the OpenDC checkout, run:

```bash
./gradlew publishToMavenLocal
```

In the OpenDC 2 checkout, run:

```bash
./gradlew publishToMavenLocal -Pversion=2.0-SNAPSHOT
```

Then build dcsim-bench, measure the first five points of the example grid, and plot the results.
In this repository, run:

```bash
./gradlew installDist
build/install/dcsim-bench/bin/dcsim-bench measure \
    --grid src/main/resources/grids/public.json --traces . \
    --out build/profiler --max-points 5
./gradlew plots
```

The five runs take less than a minute.
The measurements are in `build/profiler/measurements.csv`, and the figures are in
`build/profiler/figures`.

To measure the rest of the example grid, run the `measure` command again without `--max-points`.

## License

dcsim-bench is distributed under the MIT license. See [LICENSE.txt](LICENSE.txt).
