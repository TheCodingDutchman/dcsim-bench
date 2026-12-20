import hashlib
import os

import pytest
from ssh_server import PASSWORD, SshServer

from dcsim_lab.remote import LocalRemote, RemoteError, SshRemote


@pytest.fixture(scope="module")
def server(tmp_path_factory):
    running = SshServer(tmp_path_factory.mktemp("ssh"))
    yield running
    running.close()


def over_ssh(server: SshServer, host: str = "das5", **settings) -> SshRemote:
    settings = {"ask": None} | settings
    return SshRemote(host, config=server.config, known_hosts=server.known_hosts, **settings)


@pytest.fixture(params=["this machine", "over ssh"])
def remote(request, server):
    connected = LocalRemote() if request.param == "this machine" else over_ssh(server)
    yield connected
    connected.close()


def test_a_command_gives_its_output(remote):
    assert remote.run("echo one && echo two") == "one\ntwo\n"


def test_a_command_that_fails_is_refused_with_what_it_said(remote):
    with pytest.raises(RemoteError, match="`echo no such queue >&2; exit 3` ended with exit code 3: no such queue"):
        remote.run("echo no such queue >&2; exit 3")

    assert remote.run("echo partly; exit 3", check=False) == "partly\n"


def test_text_is_written_to_a_file(remote, tmp_path):
    remote.write(str(tmp_path / "grid.json"), '{"a": "grid with spaces and \'quotes\'"}\n')

    assert (tmp_path / "grid.json").read_text() == '{"a": "grid with spaces and \'quotes\'"}\n'


def test_a_file_is_put_whole_and_under_its_name_only_then(remote, tmp_path):
    local = tmp_path / "bundle.tar"
    local.write_bytes(os.urandom(3_000_000))

    (tmp_path / "there").mkdir()

    remote.put(local, str(tmp_path / "there" / "bundle.tar"))

    arrived = tmp_path / "there" / "bundle.tar"
    assert hashlib.sha256(arrived.read_bytes()).digest() == hashlib.sha256(local.read_bytes()).digest()
    assert [file.name for file in (tmp_path / "there").iterdir()] == ["bundle.tar"]


def test_a_file_that_cannot_be_put_is_refused(remote, tmp_path):
    local = tmp_path / "small"
    local.write_text("small")

    with pytest.raises(RemoteError, match="did not reach"):
        remote.put(local, str(tmp_path / "no such directory" / "small"))


def test_files_are_fetched_as_one_stream_into_the_same_layout(remote, tmp_path):
    out = tmp_path / "out"
    (out / "rows").mkdir(parents=True)
    (out / "rows" / "a-1.csv").write_text("point,repeat\na,1\n")
    (out / "timeline").mkdir()
    (out / "timeline" / "a-1.csv").write_bytes(os.urandom(500_000))
    (out / "logs").mkdir()
    (out / "logs" / "a.log").write_text("not asked for")

    remote.fetch(str(out), ["rows/a-1.csv", "timeline/a-1.csv"], tmp_path / "home")

    assert (tmp_path / "home" / "rows" / "a-1.csv").read_text() == "point,repeat\na,1\n"
    assert (tmp_path / "home" / "timeline" / "a-1.csv").read_bytes() == (out / "timeline" / "a-1.csv").read_bytes()
    assert not (tmp_path / "home" / "logs").exists()


def test_a_file_that_is_not_there_fails_the_fetch(remote, tmp_path):
    (tmp_path / "out").mkdir()

    with pytest.raises(RemoteError, match="rows/missing.csv"):
        remote.fetch(str(tmp_path / "out"), ["rows/missing.csv"], tmp_path / "home")


def test_a_command_over_ssh_runs_under_a_login_shell_as_the_configured_user(server):
    remote = over_ssh(server)

    remote.run("true")

    assert remote.user == "tester"
    assert server.commands[-1] == "bash -lc true"


def test_a_host_whose_key_is_not_known_is_refused(server, tmp_path):
    (tmp_path / "known_hosts").write_text("")

    with pytest.raises(RemoteError, match="The host key of 127.0.0.1 is not in known_hosts. Log in once with `ssh das5`"):
        SshRemote("das5", config=server.config, known_hosts=tmp_path / "known_hosts", ask=None)


def test_a_login_without_an_accepted_key_asks_for_a_password(server):
    asked = []

    def ask(prompt: str) -> str:
        asked.append(prompt)
        return PASSWORD

    remote = over_ssh(server, "without-a-key", ask=ask)

    assert remote.run("echo in") == "in\n"
    assert asked == ["Password, or passphrase of the key, of tester@127.0.0.1: "]


def test_a_refused_login_says_what_was_tried(server):
    with pytest.raises(RemoteError, match="127.0.0.1 refused the login of tester. dcsim-lab tries the SSH agent"):
        over_ssh(server, "without-a-key", ask=lambda prompt: "a wrong password")


def test_a_host_behind_a_jump_host_is_reached_through_it(server):
    remote = over_ssh(server, "behind-the-gate")

    assert remote.run("echo through") == "through\n"
    assert server.tunnels[-1] == ("127.0.0.1", server.port)
    assert len(remote.clients) == 2


def test_a_host_behind_a_proxy_command_is_reached_through_it(server):
    remote = over_ssh(server, "through-a-command")

    assert remote.run("echo relayed") == "relayed\n"


def test_a_host_that_does_not_answer_is_named(server, tmp_path):
    (tmp_path / "config").write_text("Host gone\n  HostName 127.0.0.1\n  Port 1\n")

    with pytest.raises(RemoteError, match="127.0.0.1 cannot be reached"):
        SshRemote("gone", config=tmp_path / "config", known_hosts=server.known_hosts, ask=None)


def test_a_lost_connection_is_said_in_plain_words_with_what_to_do(server):
    remote = over_ssh(server)
    remote.clients[-1].get_transport().close()

    with pytest.raises(RemoteError, match="The connection to das5 is lost.*Run the command again"):
        remote.run("echo back")
