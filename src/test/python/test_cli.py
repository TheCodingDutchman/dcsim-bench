import json
import os
import shutil
from dataclasses import replace

import pytest
import slurm_stub
import stub
from conftest import ROOT

from dcsim_lab import Dispatch, Experiment, Grid, Part, Workload, cli, das5, experiments
from dcsim_lab.remote import LocalRemote

POINTS = [f"tiny-t{tasks}-h8-x1024m" for tasks in (1, 2, 3)]
TINY = Part(
    "tiny",
    "What does a test cost?",
    Grid(workloads=[Workload.synthetic("tiny", hosts=[8], tasks=[1, 2, 3])], max_heap_mb=[1024], point_timeout_minutes=10),
)
SENT = Part("sent", "What does a server make of a test?", TINY.grid, command=Dispatch())
TESTS = Experiment("tests", "What do tests cost?", (TINY, replace(TINY, name="tiny-again")))
ON_A_SERVER = Experiment("on-a-server", "What does a server make of tests?", (SENT,))
BOTH_WAYS = Experiment(
    "both-ways", "Is a server faster than this machine?", (replace(SENT, name="sent-too"), replace(TINY, name="tiny-too"))
)


@pytest.fixture
def places(tmp_path, monkeypatch) -> list[str]:
    home = stub.install(tmp_path / "bench", POINTS)
    (home / "das5").mkdir()
    shutil.copy(ROOT / "das5" / "profile.sbatch", home / "das5")
    monkeypatch.setattr(experiments, "ALL", (*experiments.ALL, TESTS, ON_A_SERVER, BOTH_WAYS))

    slurm_home = tmp_path / "slurm"
    monkeypatch.setenv("PATH", f"{slurm_stub.install(slurm_home)}{os.pathsep}{os.environ['PATH']}")
    monkeypatch.setenv("WORK", str(tmp_path / "node-local"))
    cluster = das5.Cluster(LocalRemote(shell=("bash", "-c")), str(tmp_path / "cluster"))
    monkeypatch.setattr(das5.Cluster, "reached", classmethod(lambda cls, *asked: cluster))

    return ["tiny", "--results", str(tmp_path / "results"), "--bench-home", str(home)]


def rows(tmp_path, experiment: str = "tiny") -> list:
    return list((tmp_path / "results" / f"out-{experiment}" / "rows").glob("*.csv"))


def test_the_experiments_are_listed_with_their_question_their_figures_and_the_results_of_each_part(places, tmp_path, capsys):
    cli.main(["run", *places, "--max-points", "2"])
    capsys.readouterr()

    assert cli.main(["experiments", "--results", str(tmp_path / "results")]) == 0

    said = capsys.readouterr().out
    assert "tests: What do tests cost?\n    Figures: none.\n" in said
    assert f"    tiny: measure, 2 run(s) in {tmp_path / 'results' / 'out-tiny'}\n        What does a test cost?" in said
    assert "    tiny-again: measure, no results" in said
    assert "model-shape: What does the heap that a simulation needs depend on" in said
    assert "    Figures: failure-models, memory-held, slowdown, hosts, terms.\n" in said
    assert "    syn-shape: search, no results" in said and "        On DAS-5: 428 runs in 2.0 h" in said


def test_the_grid_of_a_part_is_printed_as_the_file_that_dcsim_bench_reads(capsys):
    assert cli.main(["grid", "syn-loader-replay"]) == 0

    [replay] = experiments.parts_named("syn-loader-replay")
    assert json.loads(capsys.readouterr().out) == replay.grid.to_json()


def test_the_grid_of_an_experiment_is_printed_only_when_it_has_one_part(places, capsys):
    assert cli.main(["grid", "on-a-server"]) == 0
    assert json.loads(capsys.readouterr().out) == SENT.grid.to_json()

    assert cli.main(["grid", "model-evaluation"]) == 1
    assert "model-evaluation has 2 parts. Name one of them: syn-test-min-memory, syn-test-min-memory-replay." in (
        capsys.readouterr().err
    )


def test_an_experiment_is_measured_part_by_part_each_into_its_own_directory(places, tmp_path):
    assert cli.main(["run", "tests", *places[1:]]) == 0

    assert len(rows(tmp_path, "tiny")) == 3 and len(rows(tmp_path, "tiny-again")) == 3


def test_the_plan_is_that_of_dcsim_bench(places, capsys):
    assert cli.main(["plan", *places]) == 0

    assert "3 points, 1 repeat(s) each" in capsys.readouterr().out


def test_run_measures_on_this_machine_with_the_options_of_the_command_line(places, tmp_path):
    code = cli.main(["run", *places, "--only", ",".join(POINTS[:2]), "--max-points", "5", "--histogram", "--keep-recordings"])

    measured = stub.calls(tmp_path / "bench")[-1]
    assert code == 0 and len(rows(tmp_path)) == 2
    assert measured[0] == "measure"
    assert measured[-6:] == ["--only", ",".join(POINTS[:2]), "--max-points", "5", "--histogram", "--keep-recordings"]


def test_das5_run_passes_every_option_of_the_command_line_to_sbatch(places, tmp_path):
    code = cli.main(
        [
            "das5", "run", *places,
            "--time", "00:15:00", "--throttle", "2", "--partition", "defq", "--exclude", "node001,node002",
            "--begin", "now", "--sbatch-arg=--mem=60G", "--sbatch-arg=--constraint=cpunode", "--points", "1-2",
            "--point-timeout-minutes", "5", "--histogram", "--poll", "0",
        ]
    )

    [submitted] = slurm_stub.submissions(tmp_path / "slurm")
    assert code == 0
    assert slurm_stub.option(submitted, "--array") == "1-2%2"
    assert {"--time=00:15:00", "--partition=defq", "--exclude=node001,node002", "--begin=now"} <= set(submitted)
    assert {"--mem=60G", "--constraint=cpunode"} <= set(submitted)
    assert submitted[-2:] == ["measure", "--histogram"]
    assert '"pointTimeoutMinutes": 5' in (tmp_path / "cluster" / "runs" / "tiny" / "out" / "grid.json").read_text()
    assert len(rows(tmp_path)) == 2


def test_das5_without_a_throttle_lets_every_task_run_at_once(places, tmp_path):
    cli.main(["das5", "submit", *places, "--throttle", "0"])

    [submitted] = slurm_stub.submissions(tmp_path / "slurm")
    assert slurm_stub.option(submitted, "--array") == "1-3"
    assert slurm_stub.option(submitted, "--time") == "20"


def test_das5_submit_returns_without_collecting_and_the_other_steps_follow(places, tmp_path, capsys):
    assert cli.main(["das5", "submit", *places]) == 0
    assert not rows(tmp_path)

    assert cli.main(["das5", "status", *places]) == 0
    assert "tiny: 3 of 3 points have a result, 0 running, 0 queued" in capsys.readouterr().out

    assert cli.main(["das5", "collect", *places]) == 0
    assert len(rows(tmp_path)) == 3

    assert cli.main(["das5", "cancel", *places]) == 0
    assert "tiny: cancelled 0 job(s)" in capsys.readouterr().out


def test_das5_run_fails_when_a_point_left_no_result(places, tmp_path, capsys):
    stub.install(tmp_path / "bench", POINTS, failing=[POINTS[2]])

    assert cli.main(["das5", "run", *places, "--poll", "0"]) == 1
    assert "tiny: 1 point(s) left no result: 3." in capsys.readouterr().out


def test_the_runs_on_opendc2_have_a_directory_of_their_own_in_every_step(places, tmp_path, capsys):
    assert cli.main(["das5", "run", *places, "--opendc2", "--poll", "0"]) == 0

    [submitted] = slurm_stub.submissions(tmp_path / "slurm")
    assert submitted[-2:] == ["measure", "--opendc2"]
    assert slurm_stub.option(submitted, "--job-name") == "dcsim-tiny-opendc2.0"
    assert len(rows(tmp_path, "tiny-opendc2")) == 3

    assert cli.main(["das5", "status", *places, "--opendc2"]) == 0
    assert "tiny-opendc2: 3 of 3 points have a result" in capsys.readouterr().out


def test_das5_check_needs_no_experiment_and_das5_throttle_takes_one(places, tmp_path, capsys):
    assert cli.main(["das5", "check"]) == 0
    assert "directory: " in capsys.readouterr().out

    slurm_stub.queue(tmp_path / "slurm", "77_[1-3%4]|dcsim-tiny.0|PENDING||JobArrayTaskLimit")
    assert cli.main(["das5", "throttle", *places, "--throttle", "16"]) == 0
    assert slurm_stub.updates(tmp_path / "slurm") == [["update", "JobId=77", "ArrayTaskThrottle=16"]]


def test_what_is_refused_is_said_in_plain_words(places, capsys):
    assert cli.main(["das5", "status"]) == 1
    assert "Name an experiment." in capsys.readouterr().err

    assert cli.main(["run", "tinny", *places[1:]]) == 1
    assert "There is no experiment and no part 'tinny'" in capsys.readouterr().err

    assert cli.main(["das5", "run", *places, "--points", "first"]) == 1
    assert "'first' is not a list of points" in capsys.readouterr().err


def test_dispatch_sends_a_part_to_the_server_and_the_project_that_were_named(places, tmp_path):
    code = cli.main(["dispatch", "sent", *places[1:], "--api-url", "https://opendc.example.org", "--project", "second", "--dry-run"])

    sent = stub.calls(tmp_path / "bench")[-1]
    out = tmp_path / "results" / "out-sent"
    assert code == 0
    assert sent[:8] == ["experiments", "dispatch", "--grid", str(out / "grid.json"), "--traces", ".", "--out", str(out)]
    assert sent[8:] == ["--api-url", "https://opendc.example.org", "--project", "second", "--dry-run"]


def test_dispatch_runs_in_a_project_named_after_the_part_unless_told_otherwise(places, tmp_path):
    cli.main(["dispatch", "on-a-server", *places[1:], "--api-url", "https://opendc.example.org"])

    assert stub.calls(tmp_path / "bench")[-1][-2:] == ["--project", "sent"]


def test_an_experiment_with_parts_for_both_is_measured_here_and_sent_to_a_server_part_by_part(places, tmp_path):
    assert cli.main(["run", "both-ways", *places[1:]]) == 0

    assert len(rows(tmp_path, "tiny-too")) == 3 and not (tmp_path / "results" / "out-sent-too").exists()
    assert stub.calls(tmp_path / "bench")[-1][0] == "measure"

    assert cli.main(["dispatch", "both-ways", *places[1:], "--api-url", "https://opendc.example.org", "--dry-run"]) == 0

    sent = stub.calls(tmp_path / "bench")[-1]
    assert sent[:2] == ["experiments", "dispatch"] and sent[-3:-1] == ["--project", "sent-too"]


def test_a_part_runs_only_where_its_command_runs(places, tmp_path, capsys):
    assert cli.main(["run", "sent", *places[1:]]) == 1
    assert "sent runs on an OpenDC server. Use `dcsim-lab dispatch sent" in capsys.readouterr().err

    assert cli.main(["das5", "run", "sent", *places[1:]]) == 1
    assert "sent runs on an OpenDC server" in capsys.readouterr().err

    assert cli.main(["dispatch", *places, "--api-url", "https://opendc.example.org"]) == 1
    assert "tiny is measured by dcsim-bench itself. Use `dcsim-lab run tiny`" in capsys.readouterr().err

    assert not stub.calls(tmp_path / "bench")
