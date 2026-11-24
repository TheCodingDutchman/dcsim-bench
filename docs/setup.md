# Set up

This page takes you from a new clone to a working build.

## What you need

- Linux. dcsim-bench reads CPU time and memory use from `/proc`, which only Linux has.
  It also builds and runs on other systems, but it leaves those measurements empty there.
- JDK 21.
- [uv](https://docs.astral.sh/uv/), to plot the results. uv installs the right Python version
  for you.
- An OpenDC checkout that contains the SDK modules `opendc-sdk-model` and `opendc-sdk-runner`.

## Use the devcontainer instead

The repository comes with a devcontainer: a Docker container that has JDK 21, uv and the OpenDC
SDK.
With it, you need only Docker and an editor that supports devcontainers, such as Visual Studio
Code.
Open the repository in the container, and continue at [Build and test](#build-and-test).

When the container is created, it clones the `master` branch of
[Stefan9110/OpenDCS](https://github.com/Stefan9110/OpenDCS) to `~/opendc` and publishes the SDK
from there.
This takes a few minutes.
To publish the latest `master` later, run `.devcontainer/post-create.sh` again.
To measure a change of your own to OpenDC, make it in `~/opendc` and run
`./gradlew publishToMavenLocal` there.

The container shares the repository folder with your machine, so the measurements in `build/`
remain when you remove the container.
Gradle's caches and the local Maven repository are kept in two Docker volumes,
`dcsim-bench-gradle` and `dcsim-bench-m2`, so a new container does not download them again.
The `dcsim-bench` command is already on the `PATH` in the container, once you have run
`./gradlew installDist`.

## Publish the OpenDC SDK

dcsim-bench runs its simulations through the OpenDC SDK.
The build takes the SDK from your local Maven repository, so you have to publish it there first.
In the OpenDC checkout, run:

```bash
./gradlew publishToMavenLocal
```

If you skip this step, the build fails because it cannot find the SDK.
Repeat the step whenever you change OpenDC and want to measure the change.

dcsim-bench builds against OpenDC version `3.0-SNAPSHOT`, which is set in `gradle.properties`.
To build against another version that you published, add `-PopendcVersion=<version>` to a Gradle
command.

## Build and test

In the dcsim-bench checkout, run:

```bash
./gradlew build
```

This compiles the code, checks its formatting and runs the Kotlin tests.
The tests start real simulations, so they take about half a minute.

The plotting tool is a Python package in the same repository.
To run its tests, run:

```bash
./gradlew pythonTest
```

## Install the command-line tool

```bash
./gradlew installDist
```

This writes the `dcsim-bench` command to `build/install/dcsim-bench/bin/`.
Add that directory to your `PATH`, so that you can type `dcsim-bench` as the rest of this
documentation does:

```bash
export PATH="$PATH:$(pwd)/build/install/dcsim-bench/bin"
```

To check that it works, run:

```bash
dcsim-bench --help
```

Run `installDist` again after you change the code.

## Preview this documentation

This documentation is a [Zensical](https://zensical.org) site.
Its pages are the Markdown files in `docs/`.
To preview the site while you edit, run:

```bash
uv run --group docs zensical serve
```

Then open <http://localhost:8000>.

## Next step

[Run locally](run-locally.md) on the example traces.
