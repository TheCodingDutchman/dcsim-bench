from __future__ import annotations

import getpass
import io
import shlex
import shutil
import subprocess
import tarfile
import tempfile
from collections.abc import Callable
from pathlib import Path
from typing import BinaryIO

import paramiko

CHUNK_BYTES = 1 << 20
KEEPALIVE_SECONDS = 30
CONNECT_TIMEOUT_SECONDS = 30
NO_EXIT_STATUS = -1
NO_AUTHENTICATION_METHODS = "No authentication methods available"

SSH_CONFIG = Path("~/.ssh/config").expanduser()
LOGIN_SHELL = ("bash", "-lc")


class RemoteError(ValueError):
    pass


class Remote:
    name: str
    user: str

    def stream(self, command: str, source: BinaryIO, sink: Callable[[BinaryIO], object]) -> tuple:
        raise NotImplementedError

    def close(self) -> None:
        pass

    def run(self, command: str, check: bool = True, feed: bytes = b"") -> str:
        code, output, errors = self.stream(command, io.BytesIO(feed), lambda stdout: stdout.read())

        if check and code != 0:
            said = errors.strip() or output.decode(errors="replace").strip()
            raise RemoteError(f"On {self.name}, `{command}` ended with exit code {code}: {said}")

        return output.decode(errors="replace")

    def write(self, file: str, text: str) -> None:
        self.run(f"cat > {shlex.quote(file)}", feed=text.encode())

    def put(self, local: Path, file: str) -> None:
        part = shlex.quote(f"{file}.part")
        command = f"cat > {part} && mv {part} {shlex.quote(file)}"

        with local.open("rb") as source:
            code, output, errors = self.stream(command, source, lambda stdout: stdout.read())
        if code != 0:
            raise RemoteError(f"{local} did not reach {self.name}:{file}: {errors.strip()}")

    def fetch(self, directory: str, files: list[str], into: Path) -> None:
        if not files:
            return

        into.mkdir(parents=True, exist_ok=True)
        listed = "".join(f"{file}\n" for file in files).encode()

        def unpack(stdout: BinaryIO) -> None:
            with tarfile.open(fileobj=stdout, mode="r|") as archive:
                archive.extractall(into, filter="data")

        try:
            code, unpacked, errors = self.stream(f"tar -C {shlex.quote(directory)} -cf - -T -", io.BytesIO(listed), unpack)
        except tarfile.TarError as broken:
            raise RemoteError(f"The files of {self.name}:{directory} did not arrive whole: {broken}") from None
        if code != 0:
            raise RemoteError(f"tar on {self.name} could not read every file of {directory}: {errors.strip()}")


class LocalRemote(Remote):
    def __init__(self, shell: tuple[str, ...] = LOGIN_SHELL) -> None:
        self.shell = shell
        self.name = "this machine"
        self.user = getpass.getuser()

    def stream(self, command: str, source: BinaryIO, sink: Callable[[BinaryIO], object]) -> tuple:
        with tempfile.TemporaryFile() as errors:
            process = subprocess.Popen([*self.shell, command], stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=errors)

            try:
                shutil.copyfileobj(source, process.stdin, CHUNK_BYTES)
                process.stdin.close()
            except BrokenPipeError:
                pass

            try:
                result = sink(process.stdout)
            finally:
                process.stdout.close()
                code = process.wait()

            errors.seek(0)
            return code, result, errors.read().decode(errors="replace")


class SshRemote(Remote):
    def __init__(
        self,
        host: str,
        user: str | None = None,
        config: Path = SSH_CONFIG,
        known_hosts: Path | None = None,
        ask: Callable[[str], str] | None = getpass.getpass,
    ) -> None:
        self.config = paramiko.SSHConfig.from_path(config) if config.is_file() else paramiko.SSHConfig()
        self.known_hosts = known_hosts
        self.ask = ask
        self.clients: list[paramiko.SSHClient] = []

        self.name = host
        self.user = user or self.config.lookup(host).get("user") or getpass.getuser()
        self.login(host, self.user)

    def close(self) -> None:
        for client in reversed(self.clients):
            client.close()
        self.clients = []

    def stream(self, command: str, source: BinaryIO, sink: Callable[[BinaryIO], object]) -> tuple:
        try:
            channel = self.clients[-1].get_transport().open_session()
            channel.exec_command(shlex.join([*LOGIN_SHELL, command]))
            self.send(channel, source)

            result = sink(channel.makefile("rb"))
            errors = channel.makefile_stderr("rb").read().decode(errors="replace")
            code = channel.recv_exit_status()
            channel.close()
        except (paramiko.SSHException, OSError, EOFError) as lost:
            raise self.lost(lost) from None

        if code == NO_EXIT_STATUS:
            raise self.lost("the command ended without an exit status")

        return code, result, errors

    @staticmethod
    def send(channel: paramiko.Channel, source: BinaryIO) -> None:
        try:
            while chunk := source.read(CHUNK_BYTES):
                channel.sendall(chunk)
            channel.shutdown_write()
        except OSError:
            if not channel.exit_status_ready():
                raise

    def lost(self, why) -> RemoteError:
        return RemoteError(
            f"The connection to {self.name} is lost: {why or type(why).__name__}. "
            "Jobs that were submitted keep running. Run the command again to go on from there."
        )

    def login(self, host: str, user: str | None = None, jumps: list[str] | None = None) -> paramiko.SSHClient:
        asked_user, at, address = host.rpartition("@")
        alias, colon, asked_port = address.partition(":")

        known = self.config.lookup(alias)
        hostname = known.get("hostname", alias)
        port = int(asked_port or known.get("port", 22))
        username = user or asked_user or known.get("user") or getpass.getuser()
        keys = [key for key in known.get("identityfile", []) if Path(key).is_file()]

        own = known.get("proxyjump", "none")
        jumps = jumps or ([] if own.lower() == "none" else own.split(","))
        gate = self.login(jumps[-1], jumps=jumps[:-1]) if jumps else None
        proxy_command = known.get("proxycommand")

        def tunnel():
            if gate:
                return gate.get_transport().open_channel("direct-tcpip", (hostname, port), ("", 0))

            return paramiko.ProxyCommand(proxy_command) if proxy_command else None

        client = paramiko.SSHClient()
        if self.known_hosts:
            client.load_host_keys(str(self.known_hosts))
        else:
            client.load_system_host_keys()
        client.set_missing_host_key_policy(paramiko.RejectPolicy())

        settings = {"port": port, "username": username, "key_filename": keys or None, "timeout": CONNECT_TIMEOUT_SECONDS}
        try:
            try:
                client.connect(hostname, sock=tunnel(), **settings)
            except paramiko.SSHException as refused:
                if self.ask is None or not self.is_a_refused_login(refused):
                    raise

                secret = self.ask(f"Password, or passphrase of the key, of {username}@{hostname}: ")
                client.connect(hostname, sock=tunnel(), password=secret, passphrase=secret, **settings)
        except (paramiko.SSHException, OSError) as refused:
            raise RemoteError(self.explained(refused, alias, hostname, username)) from None

        client.get_transport().set_keepalive(KEEPALIVE_SECONDS)
        self.clients.append(client)

        return client

    @staticmethod
    def is_a_refused_login(error: Exception) -> bool:
        return isinstance(error, paramiko.AuthenticationException) or NO_AUTHENTICATION_METHODS in str(error)

    def explained(self, error: Exception, alias: str, hostname: str, username: str) -> str:
        if isinstance(error, paramiko.BadHostKeyException):
            return f"The host key of {hostname} is not the one in known_hosts. Check the host before logging in."

        if self.is_a_refused_login(error):
            return (
                f"{hostname} refused the login of {username}. "
                "dcsim-lab tries the SSH agent, the keys of ~/.ssh and of ~/.ssh/config, then a password."
            )

        if isinstance(error, paramiko.SSHException) and "known_hosts" in str(error):
            return f"The host key of {hostname} is not in known_hosts. Log in once with `ssh {alias}` and accept it."

        if isinstance(error, paramiko.SSHException):
            return f"{hostname} did not accept the SSH connection: {error}"

        return f"{hostname} cannot be reached: {error}"
