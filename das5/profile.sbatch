#!/bin/bash
#SBATCH --job-name=dcsim-bench
#SBATCH --nodes=1
#SBATCH --exclusive
#SBATCH --time=00:40:00
#SBATCH --output=dcsim-bench-%j.out
#
# Measures one point of a grid on one DAS-5 node.
# The guide is at https://thecodingdutchman.github.io/bench-opendc/das5/.
#
# Submit this script as a job array: task N measures the N-th point that `dcsim-bench plan` lists.
# A task whose point already has a result does nothing, so an array can be resubmitted as it is.
# Without an array, the job measures the next MAX_POINTS points that have no result.
#
# Keep the time limit a few minutes above the grid's pointTimeoutMinutes, because a job that
# SLURM cancels writes no result.
#
# The arguments after the script name are the dcsim-bench command to run in place of `measure`,
# such as `experiments find-min-memory --increase-after`.
#
# Required variables:
#   BENCH_HOME       the unpacked bundle
#   GRID             the grid file
#   TRACES           the directory that the trace paths in the grid are relative to
#   OUT              the output directory
#
# Optional variables:
#   WORK             a node-local directory for temporary files, tried before /local/$USER and /tmp/$USER
#   MAX_POINTS       the number of points to measure without an array (default 1)
#   POINT_OFFSET     added to the array index, for a grid with more points than an array may have (default 0)
#   HISTOGRAM        set to 1 to record which classes fill the heap
#   KEEP_RECORDINGS  set to 1 to keep the recording of each run in $OUT/recordings
set -euo pipefail

module load java/jdk-21
cd "$BENCH_HOME"

work=""
for base in ${WORK:+"$WORK"} "/local/$USER" "/tmp/$USER"; do
  candidate="$base/dcsim-bench-${SLURM_JOB_ID:-$$}"
  if mkdir -p "$candidate" 2>/dev/null; then
    work="$candidate"
    break
  fi
done

if [[ -z "$work" ]]; then
  echo "no writable node-local directory on $(hostname); exclude it with sbatch --exclude=$(hostname)"
  exit 1
fi

echo "work directory: $work on $(hostname)"
trap 'rm -rf "$work"' EXIT

command=("$@")
if [[ ${#command[@]} -eq 0 ]]; then
  command=(measure)
fi

selection=(--max-points "${MAX_POINTS:-1}")
if [[ -n "${SLURM_ARRAY_TASK_ID:-}" ]]; then
  index=$((SLURM_ARRAY_TASK_ID + ${POINT_OFFSET:-0}))
  point=$(bin/dcsim-bench plan --grid "$GRID" --traces "$TRACES" | awk '/ heap /{print $1}' | sed -n "${index}p")
  if [[ -z "$point" ]]; then
    echo "the grid has no point ${index}"
    exit 0
  fi
  selection=(--only "$point")
fi

bin/dcsim-bench "${command[@]}" \
  --grid "$GRID" \
  --traces "$TRACES" \
  --out "$OUT" \
  --work "$work" \
  "${selection[@]}" \
  ${HISTOGRAM:+--histogram} \
  ${KEEP_RECORDINGS:+--keep-recordings}
