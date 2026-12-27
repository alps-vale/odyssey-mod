from __future__ import annotations

import json
import os
import signal
import socket
import subprocess
import sys
import threading
from pathlib import Path

LIMIT = 1 << 17
ORDER = ("client", "screen", "server", "link", "backend", "postgres")


def call(state: Path, request: dict, fds: tuple[int, ...] = ()) -> dict:
    with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET) as sock:
        sock.connect(str(state / "host.sock"))
        socket.send_fds(sock, [json.dumps(request).encode()], fds)
        reply = json.loads(sock.recv(LIMIT) or b'{"error": "the sandbox stopped"}')
    if "error" in reply:
        sys.exit(f"play: {reply['error']}")
    return reply


class Host:
    def __init__(self, state: Path) -> None:
        self.state = state
        self.parts: dict[str, subprocess.Popen] = {}
        self.lock = threading.Lock()

    def start(self, name: str, argv: list[str], env: dict, cwd: str) -> dict:
        self.stop([name])
        with (self.state / f"{name}.log").open("wb") as log:
            self.parts[name] = subprocess.Popen(argv, env=os.environ | env, cwd=cwd, stdin=subprocess.DEVNULL, stdout=log,
                                                stderr=subprocess.STDOUT, start_new_session=True)
        return {}

    def stop(self, names: list[str]) -> dict:
        for name in names:
            part = self.parts.pop(name, None)
            if part is None or part.poll() is not None:
                continue
            os.killpg(part.pid, signal.SIGINT if name in ("postgres", "backend") else signal.SIGTERM)
            try:
                part.wait(8)
            except subprocess.TimeoutExpired:
                os.killpg(part.pid, signal.SIGKILL)
                part.wait()
        return {}

    def status(self) -> dict:
        return {name: part.poll() is None for name, part in list(self.parts.items())}

    def execute(self, conn: socket.socket, fds: list[int], argv: list[str], env: dict, cwd: str) -> dict:
        process = subprocess.Popen(argv, env=os.environ | env, cwd=cwd, stdin=subprocess.DEVNULL, stdout=fds[0], stderr=fds[1],
                                   start_new_session=True)

        def abandon() -> None:
            try:
                if not conn.recv(1):
                    os.killpg(process.pid, signal.SIGKILL)
            except OSError:
                pass

        threading.Thread(target=abandon, daemon=True).start()
        return {"exit": process.wait()}

    def serve(self, conn: socket.socket) -> None:
        with conn:
            data, fds, _, _ = socket.recv_fds(conn, LIMIT, 2)
            try:
                request = json.loads(data)
                action = request.pop("do")
                if action == "exec":
                    reply = self.execute(conn, fds, **request)
                elif action == "status":
                    reply = self.status()
                else:
                    with self.lock:
                        if action == "down":
                            reply = self.stop(sorted(self.parts, key=lambda name: ORDER.index(name.split("-")[0])))
                        else:
                            reply = {"start": self.start, "stop": self.stop}[action](**request)
            except Exception as error:
                reply = {"error": repr(error)}
            finally:
                for fd in fds:
                    os.close(fd)
            try:
                conn.sendall(json.dumps(reply).encode())
            except OSError:
                pass


def main() -> None:
    if [name for _, name in socket.if_nameindex()] != ["lo"]:
        sys.exit("play: refusing to run where a real network is reachable")
    state = Path(sys.argv[1])
    path = state / "host.sock"
    path.unlink(missing_ok=True)
    host = Host(state)
    with socket.socket(socket.AF_UNIX, socket.SOCK_SEQPACKET) as listener:
        listener.bind(str(path))
        listener.listen()
        while True:
            conn, _ = listener.accept()
            threading.Thread(target=host.serve, args=(conn,), daemon=True).start()


if __name__ == "__main__":
    main()
