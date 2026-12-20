import os
from pathlib import Path

import pytest

from dcsim_lab.bench import Bench, BenchError

ROOT = Path(__file__).resolve().parents[3]


@pytest.fixture(scope="session")
def bench() -> Bench:
    home = os.environ.get("DCSIM_BENCH_HOME")

    try:
        return Bench.find(Path(home) if home else ROOT / "build/install/dcsim-bench")
    except BenchError:
        pytest.skip("dcsim-bench is not installed: run ./gradlew installDist")


@pytest.fixture(scope="session")
def study(bench, tmp_path_factory):
    import made_up

    return made_up.study(tmp_path_factory.mktemp("study"), bench)


@pytest.fixture(autouse=True)
def no_ssh_agent(monkeypatch):
    monkeypatch.delenv("SSH_AUTH_SOCK", raising=False)
