#!/usr/bin/env bash
# Publishes the OpenDC SDK to the container's Maven local, where the build looks for it,
# and installs the plotting package's Python environment.
# Run it again to publish the latest OpenDC master.
set -euo pipefail

opendc_repo=https://github.com/Stefan9110/OpenDCS.git
opendc_branch=master
opendc_dir="$HOME/opendc"

if [ -d "$opendc_dir/.git" ]; then
    git -C "$opendc_dir" pull --ff-only
else
    git clone --depth 1 --branch "$opendc_branch" "$opendc_repo" "$opendc_dir"
fi

(cd "$opendc_dir" && ./gradlew publishToMavenLocal)

uv sync --frozen
