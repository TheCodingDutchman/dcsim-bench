# Set up

This page takes you from a new clone to a working build.

## What you need

- Linux. DCSim-Bench reads CPU time and memory use from `/proc`, which only Linux has.
  It also builds and runs on other systems, but it leaves those measurements empty there.
- JDK 21.
- [uv](https://docs.astral.sh/uv/), to plot the results. uv installs the right Python version
  for you.
- An OpenDC checkout that contains the SDK modules `opendc-sdk-model` and `opendc-sdk-runner`.
- A checkout of OpenDC 2, the release of OpenDC before the current one, which DCSim-Bench can
  [measure as well](opendc2.md).

## Use the devcontainer instead

The repository comes with a devcontainer: a Docker container that has JDK 21, uv, the OpenDC
SDK and OpenDC 2.
With it, you need only Docker and an editor that supports devcontainers, such as Visual Studio
Code.
Open the repository in the container, and continue at [Build and test](#build-and-test).

The repository holds two configurations, and your editor asks which one to open.
Choose `DCSim-Bench` with Docker.
Choose `DCSim-Bench (Podman)`, the file `.devcontainer/podman/devcontainer.json`, with Podman.

When the container is created, it clones the `master` branch of
[Stefan9110/OpenDCS](https://github.com/Stefan9110/OpenDCS) to `~/opendc` and publishes the SDK
from there.
It does the same for OpenDC 2, from the `OpenDC2-maintenance` branch of
<https://git.denerds.eu/distsys/opendc> in `~/opendc2`.
This takes a few minutes.
To publish the latest state of both branches later, run `.devcontainer/post-create.sh` again.
To measure a change of your own to OpenDC, make it in `~/opendc` and run
`./gradlew publishToMavenLocal` there.

The container shares the repository folder with your machine, so the measurements in `build/`
remain when you remove the container.
Gradle's caches and the local Maven repository are kept in two Docker volumes,
`dcsim-bench-gradle` and `dcsim-bench-m2`, so a new container does not download them again.
The `dcsim-bench` command is already on the `PATH` in the container, once you have run
`./gradlew installDist`.

## Use the Nix shell for the JDK

The repository holds a Nix flake.
`nix develop` opens a shell with JDK 21.
With direnv, the file `.envrc` opens that shell when you enter the folder.

The shell holds nothing else that DCSim-Bench needs.
Install uv yourself, and publish the SDK and OpenDC 2 as the next two sections describe.

## Publish the OpenDC SDK

DCSim-Bench runs its simulations through the OpenDC SDK.
The build takes the SDK from your local Maven repository, so you have to publish it there first.
In the OpenDC checkout, run:

```bash
./gradlew publishToMavenLocal
```

If you skip this step, the build fails because it cannot find the SDK.
Repeat the step whenever you change OpenDC and want to measure the change.

DCSim-Bench builds against OpenDC version `3.0-SNAPSHOT`, which is set in `gradle.properties`.
To build against another version that you published, add `-PopendcVersion=<version>` to a Gradle
command.

## Publish OpenDC 2

DCSim-Bench can also measure OpenDC 2, the release of OpenDC before the current one.
The build takes OpenDC 2 from your local Maven repository too, even if you never measure it.
OpenDC 2 is the `OpenDC2-maintenance` branch of <https://git.denerds.eu/distsys/opendc>.
In a checkout of that branch, run:

```bash
./gradlew publishToMavenLocal -Pversion=2.0-SNAPSHOT
```

OpenDC 2 and the current release give their modules the same names, so the version is what
keeps them apart in the repository.
DCSim-Bench builds against the version `2.0-SNAPSHOT` of OpenDC 2.
To build against another version that you published, add `-Popendc2Version=<version>` to a
Gradle command.

## Build and test

In the DCSim-Bench checkout, run:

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
