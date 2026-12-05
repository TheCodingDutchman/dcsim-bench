#!/usr/bin/env bash
# Publishes the OpenDC SDK to the container's Maven local, where the build looks for it,
# and installs the plotting package's Python environment.
# Run it again to publish the latest OpenDC master.
set -euo pipefail

opendc_repo=https://github.com/Stefan9110/OpenDCS.git
opendc_branch=master
opendc_dir="$HOME/opendc"

opendc2_repo=https://git.denerds.eu/distsys/opendc.git
opendc2_branch=OpenDC2-maintenance
opendc2_dir="$HOME/opendc2"

if [ -d "$opendc_dir/.git" ]; then
    git -C "$opendc_dir" pull --ff-only
else
    git clone --depth 1 --branch "$opendc_branch" "$opendc_repo" "$opendc_dir"
fi

(cd "$opendc_dir" && ./gradlew publishToMavenLocal)

if [ -d "$opendc2_repo/.git" ]; then
    git -C "$opendc2_repo" pull --ff-only
else
    git clone --depth 1 --branch "$opendc2_branch" "$opendc2_repo" "$opendc2_dir"
fi

(cd "$opendc2_repo" && ./gradlew publishToMavenLocal -Pversion=2.0-SNAPSHOT)

uv sync --frozen
