from __future__ import annotations

import socket
import subprocess
import sys
import threading
from pathlib import Path

import paramiko

RELAY = '''import os, socket, sys, threading

target = socket.create_connection((sys.argv[1], int(sys.argv[2])))


def to_the_target():
    while sent := os.read(0, 65536):
        target.sendall(sent)


threading.Thread(target=to_the_target, daemon=True).start()
while received := target.recv(65536):
    os.write(1, received)
'''

USER = "tester"
PASSWORD = "a password"
CHUNK_BYTES = 65536


class SshServer:
    def __init__(self, directory: Path) -> None:
        self.host_key = paramiko.ECDSAKey.generate()
        self.user_key = paramiko.ECDSAKey.generate()
        self.commands: list[str] = []
        self.tunnels: list[tuple[str, int]] = []

        self.listening = socket.socket()
        self.listening.bind(("127.0.0.1", 0))
        self.listening.listen()
        self.port = self.listening.getsockname()[1]
        threading.Thread(target=self.accept_connections, daemon=True).start()

        self.key_file = directory / "id_ecdsa"
        self.user_key.write_private_key_file(str(self.key_file))

        self.known_hosts = directory / "known_hosts"
        self.known_hosts.write_text(f"[127.0.0.1]:{self.port} {self.host_key.get_name()} {self.host_key.get_base64()}\n")

        relay = directory / "relay.py"
        relay.write_text(RELAY)

        self.config = directory / "config"
        self.config.write_text(
            f"Host das5\n  HostName 127.0.0.1\n  Port {self.port}\n  User {USER}\n  IdentityFile {self.key_file}\n"
            f"Host behind-the-gate\n  HostName 127.0.0.1\n  Port {self.port}\n  User {USER}\n"
            f"  IdentityFile {self.key_file}\n  ProxyJump das5\n"
            f"Host without-a-key\n  HostName 127.0.0.1\n  Port {self.port}\n  User {USER}\n"
            f"Host through-a-command\n  HostName 127.0.0.1\n  Port {self.port}\n  User {USER}\n"
            f"  IdentityFile {self.key_file}\n  ProxyCommand {sys.executable} {relay} %h %p\n"
        )

    def close(self) -> None:
        self.listening.close()

    def accept_connections(self) -> None:
        while True:
            try:
                connection, address = self.listening.accept()
            except OSError:
                return

            threading.Thread(target=self.serve, args=(connection,), daemon=True).start()

    def serve(self, connection: socket.socket) -> None:
        transport = paramiko.Transport(connection)
        transport.add_server_key(self.host_key)
        session = Session(self)

        try:
            transport.start_server(server=session)
        except (paramiko.SSHException, EOFError):
            return

        while transport.is_active():
            channel = transport.accept(0.2)
            if channel is not None and channel.get_id() in session.tunnels:
                threading.Thread(target=forward, args=(channel, session.tunnels[channel.get_id()]), daemon=True).start()


class Session(paramiko.ServerInterface):
    def __init__(self, server: SshServer) -> None:
        self.server = server
        self.tunnels: dict[int, tuple[str, int]] = {}

    def get_allowed_auths(self, username: str) -> str:
        return "publickey,password"

    def check_auth_publickey(self, username: str, key) -> int:
        accepted = username == USER and key == self.server.user_key
        return paramiko.AUTH_SUCCESSFUL if accepted else paramiko.AUTH_FAILED

    def check_auth_password(self, username: str, password: str) -> int:
        accepted = username == USER and password == PASSWORD
        return paramiko.AUTH_SUCCESSFUL if accepted else paramiko.AUTH_FAILED

    def check_channel_request(self, kind: str, chanid: int) -> int:
        return paramiko.OPEN_SUCCEEDED if kind == "session" else paramiko.OPEN_FAILED_ADMINISTRATIVELY_PROHIBITED

    def check_channel_direct_tcpip_request(self, chanid: int, origin, destination) -> int:
        self.tunnels[chanid] = destination
        self.server.tunnels.append(destination)
        return paramiko.OPEN_SUCCEEDED

    def check_channel_exec_request(self, channel, command: bytes) -> bool:
        self.server.commands.append(command.decode())
        threading.Thread(target=execute, args=(channel, command.decode()), daemon=True).start()
        return True


def execute(channel, command: str) -> None:
    process = subprocess.Popen(command, shell=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def feed() -> None:
        try:
            while received := channel.recv(CHUNK_BYTES):
                process.stdin.write(received)
            process.stdin.close()
        except OSError:
            pass

    threading.Thread(target=feed, daemon=True).start()

    while written := process.stdout.read(CHUNK_BYTES):
        channel.sendall(written)
    channel.sendall_stderr(process.stderr.read())
    channel.send_exit_status(process.wait())
    channel.close()


def forward(channel, destination: tuple[str, int]) -> None:
    target = socket.create_connection(destination)

    def to_the_target() -> None:
        try:
            while received := channel.recv(CHUNK_BYTES):
                target.sendall(received)
        except OSError:
            pass
        target.close()

    threading.Thread(target=to_the_target, daemon=True).start()

    try:
        while received := target.recv(CHUNK_BYTES):
            channel.sendall(received)
    except OSError:
        pass
    channel.close()
