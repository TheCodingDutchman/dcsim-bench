from __future__ import annotations

import json
import stat
from pathlib import Path

from factory import HEADER

SCRIPT = '''#!/usr/bin/env python3
import json, sys
from pathlib import Path

home = Path(__file__).resolve().parents[1]
settings = json.loads((home / "stub.json").read_text())
points, repeats = settings["points"], settings["repeats"]
arguments = sys.argv[1:]

with home.with_name(home.name + ".calls.log").open("a") as log:
    log.write(json.dumps(arguments) + "\\n")


def option(name, default=None):
    return arguments[arguments.index(name) + 1] if name in arguments else default


if arguments[0] == "plan":
    for point in points:
        print(f"{point}  heap 1024 MB  shipped model says 1 s and 100 MB")
    print(f"{len(points)} workload-host pairs")
    print(f"{len(points)} points, {repeats} repeat(s) each")
    sys.exit(0)

if arguments[0] == "workloads":
    print("trace,generated,loader,tasks,fragments,span_s,task_seconds,task_minutes,tasks_at_once,cores,steady,staggered,gpu")
    sys.exit(0)

if arguments[:2] == ["experiments", "dispatch"]:
    print("1 experiment(s) with 3 runs")
    sys.exit(0)

searching = arguments[:2] == ["experiments", "find-min-memory"]
out = Path(option("--out"))
only = option("--only")
selected = [point for point in points if only is None or point in only.split(",")]
limit = int(option("--max-points", len(selected) * repeats))
written = 0

(out / "rows").mkdir(parents=True, exist_ok=True)
for point in selected:
    for repeat in range(1, repeats + 1):
        if written >= limit or point in settings["failing"]:
            continue

        names = [point.rsplit("-x", 1)[0] + f"-x{heap}m" for heap in (100, 50)] if searching else [point]
        rows = [out / "rows" / f"{name}-{repeat}.csv" for name in names]
        if all(row.exists() for row in rows):
            continue

        for row in rows:
            cells = [row.stem.rsplit("-", 1)[0], str(repeat)] + [""] * (len(settings["header"].split(",")) - 2)
            row.write_text(settings["header"] + "\\n" + ",".join(cells) + "\\n")
        written += 1

print(f"{written} row(s) written under {out}")
'''


def install(home: Path, points: list[str], repeats: int = 1, failing: list[str] | None = None) -> Path:
    (home / "bin").mkdir(parents=True, exist_ok=True)
    executable = home / "bin" / "dcsim-bench"
    executable.write_text(SCRIPT)
    executable.chmod(executable.stat().st_mode | stat.S_IXUSR)

    (home / "stub.json").write_text(json.dumps({"points": points, "repeats": repeats, "failing": failing or [], "header": HEADER}))

    return home


def calls(home: Path) -> list[list[str]]:
    log = Path(home).with_name(Path(home).name + ".calls.log")
    return [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []
