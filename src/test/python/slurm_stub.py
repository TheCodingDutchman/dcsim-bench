from __future__ import annotations

import json
import stat
from pathlib import Path

SBATCH = '''#!/usr/bin/env python3
import json, os, subprocess, sys
from pathlib import Path

home = Path(__file__).resolve().parents[1]
state = json.loads((home / "slurm.json").read_text())
arguments = sys.argv[1:]

if arguments == ["--version"]:
    print("slurm 17.02.2")
    sys.exit(0)

with (home / "sbatch.log").open("a") as log:
    log.write(json.dumps(arguments) + "\\n")

script_at = next(index for index, argument in enumerate(arguments) if not argument.startswith("-"))
options, script, command = arguments[:script_at], arguments[script_at], arguments[script_at + 1:]
named = dict(option.split("=", 1) for option in options if "=" in option)

state["jobs"] += 1
job = state["jobs"]
(home / "slurm.json").write_text(json.dumps(state))

tasks = []
for part in named["--array"].split("%")[0].split(","):
    first, dash, last = part.partition("-")
    tasks += range(int(first), int(last or first) + 1)

exported = dict(pair.split("=", 1) for pair in named["--export"].split(",")[1:])

for task in tasks:
    output = Path(named["--output"].replace("%A", str(job)).replace("%a", str(task)))
    point = int(exported["POINT_OFFSET"]) + task

    if point in state["over_the_time_limit"]:
        output.write_text(f"slurmstepd: error: *** JOB {job} ON node001 CANCELLED AT 2026-12-10T20:00:00 DUE TO TIME LIMIT ***\\n")
    else:
        environment = os.environ | exported | {"SLURM_ARRAY_TASK_ID": str(task), "SLURM_JOB_ID": f"{job}{task}"}
        with output.open("w") as written:
            subprocess.run(["bash", script, *command], env=environment, stdout=written, stderr=subprocess.STDOUT)

print(f"Submitted batch job {job}")
'''

SQUEUE = '''#!/usr/bin/env python3
from pathlib import Path

queue = Path(__file__).resolve().parents[1] / "queue.txt"
if queue.exists():
    print(queue.read_text(), end="")
    queue.unlink()
'''

SCANCEL = '''#!/usr/bin/env python3
import json, sys
from pathlib import Path

with (Path(__file__).resolve().parents[1] / "scancel.log").open("a") as log:
    log.write(json.dumps(sys.argv[1:]) + "\\n")
'''

SCONTROL = '''#!/usr/bin/env python3
import json, sys
from pathlib import Path

home = Path(__file__).resolve().parents[1]
with (home / "scontrol.log").open("a") as log:
    log.write(json.dumps(sys.argv[1:]) + "\\n")

if sys.argv[1:] == ["show", "config"]:
    print("MaxArraySize             = 1001")
'''

MODULE = "#!/bin/sh\nexit 0\n"


def install(home: Path, over_the_time_limit=()) -> Path:
    (home / "bin").mkdir(parents=True, exist_ok=True)
    scripts = {"sbatch": SBATCH, "squeue": SQUEUE, "scancel": SCANCEL, "scontrol": SCONTROL, "module": MODULE}

    for name, script in scripts.items():
        executable = home / "bin" / name
        executable.write_text(script)
        executable.chmod(executable.stat().st_mode | stat.S_IXUSR)

    (home / "slurm.json").write_text(json.dumps({"jobs": 0, "over_the_time_limit": list(over_the_time_limit)}))

    return home / "bin"


def queue(home: Path, *lines: str) -> None:
    (home / "queue.txt").write_text("".join(f"{line}\n" for line in lines))


def submissions(home: Path) -> list[list[str]]:
    log = home / "sbatch.log"
    return [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []


def cancelled(home: Path) -> list[list[str]]:
    log = home / "scancel.log"
    return [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []


def updates(home: Path) -> list[list[str]]:
    log = home / "scontrol.log"
    calls = [json.loads(line) for line in log.read_text().splitlines()] if log.exists() else []
    return [call for call in calls if call[0] == "update"]


def option(submission: list[str], name: str) -> str | None:
    return next((argument.split("=", 1)[1] for argument in submission if argument.startswith(f"{name}=")), None)


def exported(submission: list[str]) -> dict[str, str]:
    return dict(pair.split("=", 1) for pair in option(submission, "--export").split(",")[1:])
