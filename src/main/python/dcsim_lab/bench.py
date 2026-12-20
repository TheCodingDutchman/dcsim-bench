from __future__ import annotations

import os
import re
import subprocess
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path

from .experiments import Part
from .results import GRID_FILE, WORKLOADS_FILE, refuse_older_rows

HOME_VARIABLE = "DCSIM_BENCH_HOME"
INSTALLED = Path("build/install/dcsim-bench")
EXECUTABLE = Path("bin/dcsim-bench")


class BenchError(ValueError):
    pass


@dataclass(frozen=True)
class Bench:
    home: Path

    @classmethod
    def find(cls, home: Path | None = None) -> Bench:
        home = Path(home or os.environ.get(HOME_VARIABLE) or INSTALLED)

        if not (home / EXECUTABLE).is_file():
            raise BenchError(
                f"{home} holds no dcsim-bench. Run ./gradlew installDist in the checkout of dcsim-bench, "
                f"or set {HOME_VARIABLE} to an installed distribution."
            )

        return cls(home)

    def run(self, part: Part, traces: Path, out: Path, flags: Sequence[str] = ()) -> int:
        grid = self.prepare(part, traces, out)
        measure = [*part.command.arguments(), "--grid", str(grid), "--traces", str(traces), "--out", str(out), *flags]

        return subprocess.run([str(self.home / EXECUTABLE), *measure]).returncode

    def prepare(self, part: Part, traces: Path, out: Path) -> Path:
        refuse_older_rows(out)

        grid = part.grid.write(out / GRID_FILE)
        try:
            (out / WORKLOADS_FILE).write_text(self.workloads(grid, traces))
        except BenchError as refused:
            raise BenchError(
                f"dcsim-bench refuses the grid of {part.name}: {refused}. "
                f"Its trace paths are relative to {traces.resolve()}. Name another directory with --traces."
            ) from None

        return grid

    def plan(self, grid: Path, traces: Path) -> Plan:
        return Plan.parse(self.read("plan", "--grid", str(grid), "--traces", str(traces)))

    def workloads(self, grid: Path, traces: Path) -> str:
        return self.read("workloads", "--grid", str(grid), "--traces", str(traces))

    def read(self, *arguments: str) -> str:
        done = subprocess.run([str(self.home / EXECUTABLE), *arguments], capture_output=True, text=True)
        if done.returncode != 0:
            raise BenchError(done.stderr.strip() or done.stdout.strip())

        return done.stdout


@dataclass(frozen=True)
class Plan:
    points: tuple[str, ...]
    repeats: int
    text: str

    MARK_OF_A_POINT_LINE = " heap "
    COUNTS = re.compile(r"^(\d+) points, (\d+) repeat\(s\) each$", re.MULTILINE)

    @classmethod
    def parse(cls, text: str) -> Plan:
        points = tuple(line.split()[0] for line in text.splitlines() if cls.MARK_OF_A_POINT_LINE in line)
        counts = cls.COUNTS.search(text)

        if counts is None or int(counts[1]) != len(points):
            raise BenchError(f"The plan of dcsim-bench could not be read:\n{text}")

        return cls(points=points, repeats=int(counts[2]), text=text)
