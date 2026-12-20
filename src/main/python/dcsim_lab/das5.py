from __future__ import annotations

import hashlib
import os
import re
import shlex
import tarfile
import tempfile
import time
from collections.abc import Iterable, Sequence
from dataclasses import dataclass
from pathlib import Path, PurePosixPath

from .bench import Bench, Plan
from .experiments import FindMinMemory, Part
from .remote import LocalRemote, Remote, RemoteError, SshRemote
from .results import GRID_FILE, refuse_older_rows

DEFAULT_HOST = "fs0.das5.cs.vu.nl"
HOST_VARIABLE = "DAS5_HOST"
USER_VARIABLE = "DAS5_USER"
ROOT_VARIABLE = "DAS5_ROOT"
OWN_DIRECTORY = "dcsim-lab"
JAVA_MODULE = "java/jdk-21"
JOB_SCRIPT = "das5/profile.sbatch"
TRACE_TABLES = ("tasks.parquet", "fragments.parquet")

LARGEST_ARRAY_INDEX = 1000
TASKS_AT_ONCE = 4
JOB_MINUTES_OF_A_SEARCH = 40
JOB_MINUTES_ABOVE_ITS_RUN = 10
DEFAULT_POINT_TIMEOUT_MINUTES = 30
POLL_SECONDS = 60.0

QUEUE_FORMAT = "%i|%j|%T|%N|%r"
SUBMITTED = re.compile(r"Submitted batch job (\d+)")
NOT_COLLECTED = ("logs", "work")
NO_REASON = "None"
HASH_CHUNK_BYTES = 1 << 20


@dataclass(frozen=True)
class Cluster:
    remote: Remote
    root: str

    @classmethod
    def reached(cls, host: str | None = None, user: str | None = None, root: str | None = None, here: bool = False) -> Cluster:
        if here:
            remote = LocalRemote()
        else:
            remote = SshRemote(host or os.environ.get(HOST_VARIABLE) or DEFAULT_HOST, user or os.environ.get(USER_VARIABLE))

        return cls(remote, root or os.environ.get(ROOT_VARIABLE) or f"/var/scratch/{remote.user}/{OWN_DIRECTORY}")

    def check(self) -> bool:
        remote, root = self.remote, shlex.quote(self.root)
        commands = {
            "login": "echo $(whoami) on $(hostname)",
            "java": f"module load {JAVA_MODULE} && java -version 2>&1",
            "sbatch": "sbatch --version",
            "queue": f"squeue -h -u {shlex.quote(remote.user)} -o {shlex.quote(QUEUE_FORMAT)} > /dev/null && echo squeue answers",
            "largest array": "scontrol show config | grep MaxArraySize",
            "directory": f"mkdir -p {root} && test -w {root} && echo {root} is writable",
            "clock": "date '+%H:%M on %A'",
        }
        all_passed = True

        for name, command in commands.items():
            try:
                print(f"{name}: {remote.run(command).strip().splitlines()[0]}")
            except (RemoteError, IndexError) as refused:
                print(f"{name}: FAILED. {refused or 'no answer'}")
                all_passed = False

        return all_passed


@dataclass(frozen=True)
class Jobs:
    time: str | None = None
    tasks_at_once: int | None = TASKS_AT_ONCE
    sbatch_options: Sequence[str] = ()
    points: str | None = None
    poll_seconds: float = POLL_SECONDS


class Campaign:
    def __init__(
        self, part: Part, cluster: Cluster, into: Path, jobs: Jobs = Jobs(), flags: Sequence[str] = ()
    ) -> None:
        self.part = part
        self.remote = cluster.remote
        self.into = into
        self.jobs = jobs
        self.flags = flags
        self.selected = frozenset(indices_of(jobs.points)) if jobs.points else None

        self.bundles = f"{cluster.root}/bundles"
        self.data = f"{cluster.root}/traces"
        self.home = f"{cluster.root}/runs/{part.name}"
        self.out = f"{self.home}/out"
        self.logs = f"{self.home}/slurm"
        self.plan_file = f"{self.home}/plan.txt"

    def run(self, bench: Bench, traces: Path) -> bool:
        plan = self.submit(bench, traces)
        left = self.wait(plan).missing()
        self.collect()

        if left:
            first = left[0]
            print(
                f"{self.part.name}: {len(left)} point(s) left no result: {ranges(left)}. "
                f"Point {first} ({plan.points[first - 1]}) ended with: {self.last_line_of(first)}"
            )

        return not left

    def submit(self, bench: Bench, traces: Path) -> Plan:
        grid = bench.prepare(self.part, traces, self.into)
        bundle = self.bundle_of(bench)

        self.remote.run(f"mkdir -p {shlex.quote(self.out)}/rows {shlex.quote(self.logs)} {shlex.quote(self.data)}")
        self.remote.write(f"{self.out}/{GRID_FILE}", grid.read_text())
        self.upload(self.part.grid.stored_traces(), traces)

        tool = f"cd {shlex.quote(bundle)} && module load {JAVA_MODULE} && bin/dcsim-bench plan"
        planned = self.remote.run(f"{tool} --grid {shlex.quote(f'{self.out}/{GRID_FILE}')} --traces {shlex.quote(self.data)}")
        self.remote.write(self.plan_file, planned)

        plan = Plan.parse(planned)
        pending = self.progress(plan).missing()
        if pending:
            self.enqueue(pending, bundle)
        else:
            print(f"{self.part.name}: no point is left to submit")

        return plan

    def status(self) -> None:
        progress = self.progress(self.plan())
        missing = progress.missing()

        print(progress.line(self.part.name))
        if missing:
            print(f"{len(missing)} point(s) have no result and are not queued: {ranges(missing)}")

    def collect(self) -> None:
        refuse_older_rows(self.into)

        skipped = " ".join(f"-not -path './{directory}/*'" for directory in NOT_COLLECTED)
        listing = self.remote.run(f"cd {shlex.quote(self.out)} && find . -type f {skipped} -printf '%P\\t%s\\n'")

        wanted = []
        for line in listing.splitlines():
            file, tab, size = line.rpartition("\t")
            here = self.into / file
            if not here.is_file() or here.stat().st_size != int(size):
                wanted.append(file)

        self.remote.fetch(self.out, wanted, self.into)
        print(f"{self.part.name}: {len(wanted)} file(s) collected into {self.into}")

    def cancel(self) -> None:
        jobs = sorted({task.job for task in self.queue()})
        if jobs:
            self.remote.run(f"scancel {' '.join(jobs)}")

        print(f"{self.part.name}: cancelled {len(jobs)} job(s)")

    def throttle(self, tasks_at_once: int) -> None:
        jobs = sorted({task.job for task in self.queue()})
        for job in jobs:
            self.remote.run(f"scontrol update JobId={job} ArrayTaskThrottle={tasks_at_once}")

        print(f"{self.part.name}: {len(jobs)} job(s) now run {tasks_at_once or 'any number of'} task(s) at once")

    def bundle_of(self, bench: Bench) -> str:
        directory = f"{self.bundles}/{digest_of(bench.home)}"
        bundle = f"{directory}/dcsim-bench"
        if "there" in self.remote.run(f"test -d {shlex.quote(bundle)} && echo there", check=False):
            return bundle

        print(f"uploading dcsim-bench to {self.remote.name}")
        whole, part, packed = (shlex.quote(directory + suffix) for suffix in ("", ".part", ".tar"))

        with tempfile.TemporaryDirectory() as scratch:
            archive = Path(scratch) / "bundle.tar"
            with tarfile.open(archive, "w", dereference=True) as tar:
                tar.add(bench.home, arcname="dcsim-bench")

            self.remote.run(f"mkdir -p {shlex.quote(self.bundles)}")
            self.remote.put(archive, f"{directory}.tar")

        self.remote.run(f"rm -rf {part} && mkdir {part} && tar -xf {packed} -C {part} && mv {part} {whole} && rm {packed}")
        return bundle

    def upload(self, stored_traces: list[str], traces: Path) -> None:
        files = [f"{trace}/{table}" for trace in stored_traces for table in TRACE_TABLES]
        if not files:
            return

        outside = [file for file in files if PurePosixPath(file).is_absolute() or ".." in PurePosixPath(file).parts]
        if outside:
            raise ValueError(f"A trace path of a grid for DAS-5 is relative to --traces. These are not: {', '.join(outside)}")

        names = " ".join(shlex.quote(file) for file in files)
        summed = self.remote.run(f"cd {shlex.quote(self.data)} && sha256sum {names} 2>/dev/null", check=False)
        there = {name.lstrip("*"): checksum for checksum, name in (line.split(maxsplit=1) for line in summed.splitlines())}

        for file in files:
            if there.get(file) != checksum_of(traces / file):
                print(f"uploading {file} to {self.remote.name}")
                self.remote.run(f"mkdir -p {shlex.quote(str(PurePosixPath(self.data, file).parent))}")
                self.remote.put(traces / file, f"{self.data}/{file}")

    def enqueue(self, points: list[int], bundle: str) -> None:
        name, jobs = self.part.name, []
        throttle = f"%{self.jobs.tasks_at_once}" if self.jobs.tasks_at_once else ""
        time_limit = self.jobs.time or str(self.job_minutes())

        for offset, tasks in blocks(points).items():
            logs = f"{self.logs}/o{offset}"
            exported = {
                "BENCH_HOME": bundle,
                "GRID": f"{self.out}/{GRID_FILE}",
                "TRACES": self.data,
                "OUT": self.out,
                "POINT_OFFSET": str(offset),
            }
            sbatch = [
                "sbatch",
                f"--time={time_limit}",
                *self.jobs.sbatch_options,
                f"--job-name={job_name(name, offset)}",
                f"--array={ranges(tasks)}{throttle}",
                f"--output={logs}/%A_%a.out",
                f"--export={','.join(['ALL', *(f'{variable}={value}' for variable, value in exported.items())])}",
                f"{bundle}/{JOB_SCRIPT}",
                *self.part.command.arguments(),
                *self.flags,
            ]

            self.remote.run(f"mkdir -p {shlex.quote(logs)}")
            answer = self.remote.run(shlex.join(sbatch))
            jobs += SUBMITTED.findall(answer)

        at_once = f", {self.jobs.tasks_at_once} at once" if self.jobs.tasks_at_once else ""
        print(f"{name}: submitted {len(points)} point(s) as job(s) {', '.join(jobs)}, with --time={time_limit}{at_once}")

    def job_minutes(self) -> int:
        run_minutes = self.part.grid.point_timeout_minutes or DEFAULT_POINT_TIMEOUT_MINUTES
        search_minutes = JOB_MINUTES_OF_A_SEARCH if isinstance(self.part.command, FindMinMemory) else 0

        return max(search_minutes, run_minutes + JOB_MINUTES_ABOVE_ITS_RUN)

    def wait(self, plan: Plan) -> Progress:
        said = None

        while True:
            progress = self.progress(plan)

            line = progress.line(self.part.name)
            if line != said:
                print(line, flush=True)
                said = line

            if not progress.queued:
                return progress
            time.sleep(self.jobs.poll_seconds)

    def plan(self) -> Plan:
        planned = self.remote.run(f"cat {shlex.quote(self.plan_file)}", check=False)
        if not planned:
            name = self.part.name
            raise ValueError(f"{name} was never submitted to {self.remote.name}. Submit it with `dcsim-lab das5 run {name}`.")

        return Plan.parse(planned)

    def progress(self, plan: Plan) -> Progress:
        listed = self.remote.run(f"ls {shlex.quote(self.out)}/rows", check=False).split()
        rows = {name.removesuffix(".csv") for name in listed}
        finished = self.part.command.finished(list(plan.points), plan.repeats, rows)

        return Progress(plan.points, frozenset(finished), tuple(self.queue()), self.selected)

    def queue(self) -> list[Task]:
        listing = self.remote.run(f"squeue -h -u {shlex.quote(self.remote.user)} -o {shlex.quote(QUEUE_FORMAT)}")
        return queued(listing, self.part.name)

    def last_line_of(self, point: int) -> str:
        offset = next(iter(blocks([point])))
        newest = f"$(ls -t {shlex.quote(f'{self.logs}/o{offset}')}/*_{point - offset}.out | head -n 1)"

        return self.remote.run(f"tail -n 1 {newest}", check=False).strip() or "no output"


@dataclass(frozen=True)
class Progress:
    points: tuple[str, ...]
    finished: frozenset[str]
    queued: tuple[Task, ...]
    selected: frozenset[int] | None

    def wanted(self) -> list[int]:
        return [point for point in range(1, len(self.points) + 1) if self.selected is None or point in self.selected]

    def done(self) -> list[int]:
        return [point for point in self.wanted() if self.points[point - 1] in self.finished]

    def missing(self) -> list[int]:
        waiting = {task.point for task in self.queued}
        return [point for point in self.wanted() if self.points[point - 1] not in self.finished and point not in waiting]

    def line(self, part: str) -> str:
        waiting = [task for task in self.queued if task.state != "RUNNING"]
        why = sorted({task.reason for task in waiting if task.reason and task.reason != NO_REASON})

        return (
            f"{part}: {len(self.done())} of {len(self.wanted())} points have a result, "
            f"{len(self.queued) - len(waiting)} running, {len(waiting)} queued"
            + (f" ({', '.join(why)})" if why else "")
        )


@dataclass(frozen=True)
class Task:
    point: int
    job: str
    state: str
    reason: str = ""


def job_name(part: str, offset: int) -> str:
    return f"dcsim-{part}.{offset}"


def queued(listing: str, part: str) -> list[Task]:
    prefix = job_name(part, 0).removesuffix("0")
    tasks = []

    for line in listing.splitlines():
        identifier, name, state, node, reason = (line.strip().split("|") + ["", "", "", ""])[:5]
        offset = name.removeprefix(prefix)
        if not name.startswith(prefix) or not offset.isdigit():
            continue

        job, underscore, array = identifier.partition("_")
        tasks += [Task(int(offset) + task, job, state, reason) for task in indices_of(array)]

    return tasks


def blocks(points: Iterable[int]) -> dict[int, list[int]]:
    tasks_by_offset: dict[int, list[int]] = {}

    for point in sorted(set(points)):
        offset = (point - 1) // LARGEST_ARRAY_INDEX * LARGEST_ARRAY_INDEX
        tasks_by_offset.setdefault(offset, []).append(point - offset)

    return tasks_by_offset


def ranges(indices: Iterable[int]) -> str:
    runs: list[list[int]] = []

    for index in sorted(set(indices)):
        if runs and index == runs[-1][1] + 1:
            runs[-1][1] = index
        else:
            runs.append([index, index])

    return ",".join(str(first) if first == last else f"{first}-{last}" for first, last in runs)


def indices_of(spec: str) -> list[int]:
    listed = spec.strip().strip("[]").split("%")[0]
    indices = []

    for part in filter(None, listed.split(",")):
        span, colon, step = part.partition(":")
        first, dash, last = span.partition("-")
        try:
            indices += range(int(first), int(last or first) + 1, int(step or 1))
        except ValueError:
            raise ValueError(f"'{spec}' is not a list of points, such as 1-50 or 3,7,20-29.") from None

    return indices


def digest_of(home: Path) -> str:
    digest = hashlib.sha256()

    for file in sorted(path for path in home.rglob("*") if path.is_file()):
        digest.update(str(file.relative_to(home)).encode())
        digest.update(checksum_of(file).encode())

    return digest.hexdigest()[:16]


def checksum_of(file: Path) -> str:
    digest = hashlib.sha256()

    with file.open("rb") as content:
        while chunk := content.read(HASH_CHUNK_BYTES):
            digest.update(chunk)

    return digest.hexdigest()
