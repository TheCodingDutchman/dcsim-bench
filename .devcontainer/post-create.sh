#!/usr/bin/env bash
# Publishes the OpenDC SDK and OpenDC 2 to the container's Maven local, where the build looks for them,
# and installs the plotting package's Python environment.
# Run it again to publish the latest state of both branches.
set -euo pipefail

# Clones one branch of an OpenDC repository, or updates the clone, and publishes it.
# Arguments after the directory go to Gradle.
publish() {
    local repo=$1 branch=$2 dir=$3
    shift 3

    if [ -d "$dir/.git" ]; then
        git -C "$dir" pull --ff-only
    else
        git clone --depth 1 --branch "$branch" "$repo" "$dir"
    fi

    (cd "$dir" && ./gradlew publishToMavenLocal "$@")
}

publish https://github.com/Stefan9110/OpenDCS.git master "$HOME/opendc"
publish https://git.denerds.eu/distsys/opendc.git OpenDC2-maintenance "$HOME/opendc2" -Pversion=2.0-SNAPSHOT

uv sync --frozen
