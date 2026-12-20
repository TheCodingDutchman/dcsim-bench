import os
import shutil

import pytest
import slurm_stub
import stub
from conftest import ROOT

from dcsim_lab import FindMinMemory, Grid, Part, Workload, das5
from dcsim_lab.bench import Bench
from dcsim_lab.das5 import Campaign, Cluster, Jobs, Task
from dcsim_lab.remote import LocalRemote

POINTS = [f"tiny-t{tasks}-h8-x1024m" for tasks in (1, 2, 3, 4, 5)]


def part(**changes) -> Part:
    grid = Grid(
        workloads=[Workload.synthetic("tiny", hosts=[8], tasks=[1, 2, 3, 4, 5], fragments=[10])],
        max_heap_mb=[1024],
        point_timeout_minutes=10,
    )
    return Part("tiny", "A test.", grid, **changes)


def installed(home, **settings) -> Bench:
    stub.install(home, POINTS, **settings)
    (home / "das5").mkdir()
    shutil.copy(ROOT / "das5" / "profile.sbatch", home / "das5")

    return Bench.find(home)


@pytest.fixture
def bench(tmp_path) -> Bench:
    return installed(tmp_path / "bench")


@pytest.fixture
def slurm_home(tmp_path, monkeypatch):
    home = tmp_path / "slurm"
    monkeypatch.setenv("PATH", f"{slurm_stub.install(home)}{os.pathsep}{os.environ['PATH']}")
    monkeypatch.setenv("WORK", str(tmp_path / "node-local"))

    return home


@pytest.fixture
def cluster(tmp_path, slurm_home) -> Cluster:
    return Cluster(LocalRemote(shell=("bash", "-c")), str(tmp_path / "cluster"))


def campaign(cluster, tmp_path, measured=None, flags=(), **jobs) -> Campaign:
    return Campaign(measured or part(), cluster, tmp_path / "results" / "out-tiny", Jobs(poll_seconds=0, **jobs), flags)


def rows(tmp_path) -> list[str]:
    return sorted(row.stem for row in (tmp_path / "results" / "out-tiny" / "rows").glob("*.csv"))


def test_a_campaign_measures_every_point_on_the_cluster_and_brings_the_rows_home(cluster, bench, slurm_home, tmp_path):
    complete = campaign(cluster, tmp_path).run(bench, tmp_path)

    assert complete
    assert rows(tmp_path) == [f"{point}-1" for point in POINTS]
    assert (tmp_path / "results" / "out-tiny" / "grid.json").is_file()
    assert (tmp_path / "results" / "out-tiny" / "workloads.csv").is_file()

    [submitted] = slurm_stub.submissions(slurm_home)
    variables = slurm_stub.exported(submitted)
    run_home = tmp_path / "cluster" / "runs" / "tiny"

    assert slurm_stub.option(submitted, "--job-name") == "dcsim-tiny.0"
    assert slurm_stub.option(submitted, "--array") == "1-5%4"
    assert slurm_stub.option(submitted, "--time") == "20", "minutes: ten above the limit of a run"
    assert submitted[-2].endswith("/dcsim-bench/das5/profile.sbatch") and submitted[-1] == "measure"
    assert variables["GRID"] == str(run_home / "out" / "grid.json") and variables["OUT"] == str(run_home / "out")
    assert variables["POINT_OFFSET"] == "0" and variables["BENCH_HOME"] == submitted[-2].removesuffix("/das5/profile.sbatch")
    assert len((run_home / "plan.txt").read_text().splitlines()) == 7


def test_a_campaign_that_is_run_again_submits_nothing(cluster, bench, slurm_home, tmp_path, capsys):
    campaign(cluster, tmp_path).run(bench, tmp_path)

    assert campaign(cluster, tmp_path).run(bench, tmp_path)

    assert len(slurm_stub.submissions(slurm_home)) == 1
    assert "tiny: no point is left to submit" in capsys.readouterr().out
    assert len(list((tmp_path / "cluster" / "bundles").iterdir())) == 1, "the tool is uploaded once"


def test_every_option_reaches_sbatch_and_the_flags_reach_the_tool(cluster, bench, slurm_home, tmp_path):
    jobs = {"time": "00:15:00", "tasks_at_once": 2, "sbatch_options": ["--partition=defq", "--mem=60G"], "points": "2-3"}

    campaign(cluster, tmp_path, flags=["--histogram", "--opendc2"], **jobs).run(bench, tmp_path)

    [submitted] = slurm_stub.submissions(slurm_home)
    assert slurm_stub.option(submitted, "--array") == "2-3%2"
    assert {"--time=00:15:00", "--partition=defq", "--mem=60G"} <= set(submitted)
    assert submitted[-3:] == ["measure", "--histogram", "--opendc2"]
    assert rows(tmp_path) == [f"{point}-1" for point in POINTS[1:3]]

    [bundle] = os.scandir(f"{cluster.root}/bundles")
    measured = [call for call in stub.calls(f"{bundle.path}/dcsim-bench") if call[0] == "measure"]
    assert len(measured) == 2 and all({"--histogram", "--opendc2"} <= set(call) for call in measured)


def test_an_option_of_sbatch_that_names_the_jobs_and_their_points_stays_that_of_dcsim_lab(cluster, bench, slurm_home, tmp_path):
    campaign(cluster, tmp_path, sbatch_options=["--job-name=mine"]).run(bench, tmp_path)

    [submitted] = slurm_stub.submissions(slurm_home)
    assert submitted.index("--job-name=mine") < submitted.index("--job-name=dcsim-tiny.0"), "sbatch takes the last one"


def test_without_a_limit_every_task_may_run_at_once(cluster, bench, slurm_home, tmp_path):
    campaign(cluster, tmp_path, tasks_at_once=None).run(bench, tmp_path)

    [submitted] = slurm_stub.submissions(slurm_home)
    assert slurm_stub.option(submitted, "--array") == "1-5"


def test_a_search_is_submitted_with_its_command_and_is_done_once_its_rows_exist(cluster, bench, slurm_home, tmp_path):
    search = part(command=FindMinMemory(tolerance_mb=8))

    campaign(cluster, tmp_path, search).run(bench, tmp_path)
    campaign(cluster, tmp_path, search).run(bench, tmp_path)

    [submitted] = slurm_stub.submissions(slurm_home)
    assert submitted[-4:] == ["experiments", "find-min-memory", "--tolerance-mb", "8"]
    assert slurm_stub.option(submitted, "--time") == "40"
    assert len(rows(tmp_path)) == 10, "the stub tries two heaps per search"


def test_a_point_that_left_no_result_is_named_with_the_last_line_of_its_output(cluster, bench, tmp_path, monkeypatch, capsys):
    home = tmp_path / "slow"
    monkeypatch.setenv("PATH", f"{slurm_stub.install(home, over_the_time_limit=[4])}{os.pathsep}{os.environ['PATH']}")

    complete = campaign(cluster, tmp_path).run(bench, tmp_path)

    said = capsys.readouterr().out
    assert not complete and len(slurm_stub.submissions(home)) == 1
    assert f"tiny: 1 point(s) left no result: 4. Point 4 ({POINTS[3]}) ended with: slurmstepd: error: *** JOB 1" in said
    assert "DUE TO TIME LIMIT" in said
    assert len(rows(tmp_path)) == 4, "the results of the other points still come home"


def test_a_point_that_left_no_result_is_submitted_when_the_campaign_runs_again(cluster, slurm_home, tmp_path):
    failing = installed(tmp_path / "bench", failing=[POINTS[1]])

    campaign(cluster, tmp_path).run(failing, tmp_path)
    campaign(cluster, tmp_path).run(failing, tmp_path)

    assert [slurm_stub.option(call, "--array") for call in slurm_stub.submissions(slurm_home)] == ["1-5%4", "2%4"]


def test_a_point_that_is_queued_is_waited_for_and_not_submitted_beside_it(cluster, bench, slurm_home, tmp_path, capsys):
    slurm_stub.queue(slurm_home, "77_3|dcsim-tiny.0|PENDING|", "78_1|dcsim-other.0|RUNNING|node001")

    campaign(cluster, tmp_path).run(bench, tmp_path)

    assert [slurm_stub.option(call, "--array") for call in slurm_stub.submissions(slurm_home)] == ["1-2,4-5%4"]
    assert "tiny: 1 point(s) left no result: 3." in capsys.readouterr().out


def test_a_grid_larger_than_a_job_array_is_submitted_in_blocks(cluster, bench, slurm_home, tmp_path, monkeypatch):
    monkeypatch.setattr(das5, "LARGEST_ARRAY_INDEX", 2)

    assert campaign(cluster, tmp_path).run(bench, tmp_path)

    submitted = slurm_stub.submissions(slurm_home)
    assert len(rows(tmp_path)) == 5
    assert [slurm_stub.option(call, "--job-name") for call in submitted] == ["dcsim-tiny.0", "dcsim-tiny.2", "dcsim-tiny.4"]
    assert [slurm_stub.option(call, "--array") for call in submitted] == ["1-2%4", "1-2%4", "1%4"]
    assert [slurm_stub.exported(call)["POINT_OFFSET"] for call in submitted] == ["0", "2", "4"]


def test_submit_returns_without_waiting_and_the_other_steps_follow(cluster, bench, slurm_home, tmp_path, capsys):
    campaign(cluster, tmp_path, points="1-3").submit(bench, tmp_path)

    assert rows(tmp_path) == [], "nothing is collected yet"
    slurm_stub.queue(slurm_home, "80_5|dcsim-tiny.0|RUNNING|node002|None")
    capsys.readouterr()

    campaign(cluster, tmp_path).status()

    said = capsys.readouterr().out
    assert "tiny: 3 of 5 points have a result, 1 running, 0 queued\n" in said
    assert "1 point(s) have no result and are not queued: 4" in said


def test_the_status_says_why_the_queued_tasks_wait(cluster, bench, slurm_home, tmp_path, capsys):
    campaign(cluster, tmp_path, points="1").run(bench, tmp_path)
    slurm_stub.queue(slurm_home, "81_[2-4%4]|dcsim-tiny.0|PENDING||PartitionTimeLimit", "81_5|dcsim-tiny.0|PENDING||BeginTime")
    capsys.readouterr()

    campaign(cluster, tmp_path).status()

    assert "tiny: 1 of 5 points have a result, 0 running, 4 queued (BeginTime, PartitionTimeLimit)" in capsys.readouterr().out


def test_the_status_of_a_part_that_was_never_submitted_says_so(cluster, tmp_path):
    with pytest.raises(ValueError, match="tiny was never submitted to this machine"):
        campaign(cluster, tmp_path).status()


def test_the_throttle_of_the_queued_jobs_is_changed_on_the_cluster(cluster, slurm_home, tmp_path):
    slurm_stub.queue(slurm_home, "77_[3-5%4]|dcsim-tiny.0|PENDING||JobArrayTaskLimit", "79_1|dcsim-tiny.1000|RUNNING|node001|None")

    campaign(cluster, tmp_path).throttle(8)

    assert slurm_stub.updates(slurm_home) == [["update", "JobId=77", "ArrayTaskThrottle=8"], ["update", "JobId=79", "ArrayTaskThrottle=8"]]


def test_cancel_ends_the_jobs_of_the_part_alone(cluster, slurm_home, tmp_path):
    slurm_stub.queue(slurm_home, "77_3|dcsim-tiny.0|PENDING|", "77_4|dcsim-tiny.0|RUNNING|node001", "78_1|dcsim-other.0|RUNNING|node001")

    campaign(cluster, tmp_path).cancel()

    assert slurm_stub.cancelled(slurm_home) == [["77"]]


def test_collect_brings_what_is_not_here_and_leaves_the_logs_on_the_cluster(cluster, bench, slurm_home, tmp_path, capsys):
    campaign(cluster, tmp_path).run(bench, tmp_path)
    here = tmp_path / "results" / "out-tiny"
    there = tmp_path / "cluster" / "runs" / "tiny" / "out"

    (here / "rows" / f"{POINTS[0]}-1.csv").unlink()
    (there / "logs").mkdir()
    (there / "logs" / "run.log").write_text("a log")
    (there / "output" / "kept").mkdir(parents=True)
    (there / "output" / "kept" / "service.parquet").write_text("a table")
    capsys.readouterr()

    campaign(cluster, tmp_path).collect()

    assert "tiny: 2 file(s) collected" in capsys.readouterr().out
    assert len(rows(tmp_path)) == 5 and (here / "output" / "kept" / "service.parquet").read_text() == "a table"
    assert not (here / "logs").exists()


def test_the_traces_of_a_grid_are_uploaded_when_the_cluster_holds_other_ones(cluster, bench, slurm_home, tmp_path, capsys):
    for table in ("tasks.parquet", "fragments.parquet"):
        (tmp_path / "traces" / "small").mkdir(parents=True, exist_ok=True)
        (tmp_path / "traces" / "small" / table).write_text(f"the {table} of a trace")

    grid = Grid(workloads=[Workload.stored("small", "traces/small", hosts=[8])], max_heap_mb=[1024])
    stored = Part("tiny", "A test.", grid)
    there = tmp_path / "cluster" / "traces" / "traces" / "small"

    campaign(cluster, tmp_path, stored).submit(bench, tmp_path)
    assert (there / "tasks.parquet").read_text() == "the tasks.parquet of a trace"
    assert capsys.readouterr().out.count("uploading traces/small") == 2

    campaign(cluster, tmp_path, stored).submit(bench, tmp_path)
    assert "uploading" not in capsys.readouterr().out

    (tmp_path / "traces" / "small" / "tasks.parquet").write_text("other tasks")
    campaign(cluster, tmp_path, stored).submit(bench, tmp_path)
    assert (there / "tasks.parquet").read_text() == "other tasks"
    assert capsys.readouterr().out.count("uploading traces/small") == 1


def test_the_check_tests_what_a_run_needs_and_submits_nothing(cluster, slurm_home, tmp_path, capsys):
    assert cluster.check()

    said = capsys.readouterr().out
    assert "sbatch: slurm 17.02.2" in said
    assert "largest array: MaxArraySize             = 1001" in said
    assert f"directory: {tmp_path / 'cluster'} is writable" in said
    assert "queue: squeue answers" in said
    assert slurm_stub.submissions(slurm_home) == []


def test_the_check_names_what_fails_and_goes_on(slurm_home, capsys):
    nowhere = Cluster(LocalRemote(shell=("bash", "-c")), "/proc/no-such-directory")

    assert not nowhere.check()

    said = capsys.readouterr().out
    assert "directory: FAILED." in said and "clock: " in said


def test_a_list_of_points_is_written_as_ranges_and_read_back():
    assert das5.ranges([3, 1, 2, 7, 9, 10, 2]) == "1-3,7,9-10"
    assert das5.indices_of("1-3,7,9-10") == [1, 2, 3, 7, 9, 10]


@pytest.mark.parametrize(("printed", "tasks"), [("5", [5]), ("[6-8%4]", [6, 7, 8]), ("[1,4-5]", [1, 4, 5]), ("1-7:3", [1, 4, 7])])
def test_the_array_that_squeue_prints_is_read(printed, tasks):
    assert das5.indices_of(printed) == tasks


def test_a_list_of_points_that_is_none_is_refused():
    with pytest.raises(ValueError, match="'first-10' is not a list of points"):
        das5.indices_of("first-10")


def test_points_beyond_the_largest_array_index_go_into_blocks_with_an_offset():
    assert das5.blocks([1, 2, 1000, 1001, 2500]) == {0: [1, 2, 1000], 1000: [1], 2000: [500]}


def test_the_queue_gives_the_points_of_one_part_whatever_way_squeue_prints_them():
    listing = (
        "12_5|dcsim-syn-export.0|RUNNING|node010|None\n"
        "12_[6-8%4]|dcsim-syn-export.1000|PENDING||JobArrayTaskLimit\n"
        "13_1|dcsim-syn-export-memory.0|PENDING||Priority\n"
        "14_2|dcsim-syn-export-replay.0|PENDING||Priority\n"
        "99|someone-elses-job|RUNNING|node011|None\n"
    )

    assert das5.queued(listing, "syn-export") == [
        Task(5, "12", "RUNNING", "None"),
        Task(1006, "12", "PENDING", "JobArrayTaskLimit"),
        Task(1007, "12", "PENDING", "JobArrayTaskLimit"),
        Task(1008, "12", "PENDING", "JobArrayTaskLimit"),
    ]
