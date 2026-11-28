#!/usr/bin/env python3
"""Test the executables in an unpacked release and capture their GUI on CI."""

import argparse
from contextlib import contextmanager
from http.client import HTTPException
import os
from pathlib import Path
import socket
import subprocess
import sys
import time
from urllib.request import urlopen


WINDOWS = sys.platform == "win32"
WINSHOT = Path(__file__).resolve().parent / "winshot"


@contextmanager
def launch(bundle, executable, args, log):
    suffix = ".exe" if WINDOWS else ""
    env = {**os.environ, "GPUI_TRACE": "1"}
    env.pop("GPUI_DOTNET_LIB", None)
    with log.open("wb") as output:
        process = subprocess.Popen(
            [str(bundle / f"{executable}{suffix}"), *args],
            cwd=bundle,
            env=env,
            stdout=output,
            stderr=subprocess.STDOUT,
            creationflags=subprocess.CREATE_NO_WINDOW if WINDOWS else 0,
        )
        try:
            yield process
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


def available_port():
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        return str(listener.getsockname()[1])


def request(port, path):
    try:
        with urlopen(f"http://127.0.0.1:{port}/{path}", timeout=1) as response:
            return response.read().decode().strip()
    except (OSError, HTTPException):
        return ""


def wait_for(description, ready, *processes):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        for process in processes:
            if process.poll() is not None:
                raise RuntimeError(f"Process {process.pid} exited with {process.returncode} while waiting for {description}")
        if ready():
            return
        time.sleep(0.2)
    raise TimeoutError(f"Timed out waiting for {description}")


def render_accepted(log):
    return any(
        "render revision" in line and line.endswith("accepted.")
        for line in log.read_text(errors="replace").splitlines()
    )


def capture(process, title, output):
    if WINDOWS:
        command = [
            "powershell.exe", "-NoProfile", "-File", str(WINSHOT / "winshot-windows.ps1"),
            "-ProcessId", str(process.pid), "-OutputPath", str(output),
        ]
    else:
        command = ["bash", str(WINSHOT / "winshot-linux.sh"), f"^{title}$", str(output)]
    result = subprocess.run(command, capture_output=True, text=True, timeout=35)
    if result.returncode:
        raise RuntimeError(f"Capture of {title} failed with exit code {result.returncode}: {result.stderr.strip()}")
    print(f"Captured {title} in {output}")


def test_gui(bundle, output):
    port = available_port()
    server_log = output / "server.log"
    client_log = output / "client.log"
    with launch(bundle, "server", ["--port", port], server_log) as server:
        wait_for("GUI server health", lambda: request(port, "health") == "ok", server)
        with launch(bundle, "client", ["127.0.0.1", port, "--connect"], client_log) as client:
            wait_for("client join", lambda: len(request(port, "state").splitlines()) > 1, server, client)
            wait_for("accepted GUI frames", lambda: render_accepted(server_log) and render_accepted(client_log), server, client)
            capture(server, "LMP Server", output / "server.png")
            capture(client, "LMP Client", output / "client.png")
            print("Packaged GUI client joined the packaged server and both rendered.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--gui", action="store_true")
    args = parser.parse_args()
    bundle = args.bundle.resolve(strict=True)
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)

    try:
        port = available_port()
        with launch(bundle, "server", ["--headless", "--port", port], output / "headless.log") as server:
            wait_for("headless server health", lambda: request(port, "health") == "ok", server)
            if request(port, "state") != "0":
                raise RuntimeError("Expected the headless server to start with an empty world")
            print("Packaged headless server passed /health and /state.")

        if args.gui:
            test_gui(bundle, output)
    except (RuntimeError, OSError, subprocess.SubprocessError) as error:
        print(f"::error::{error}", file=sys.stderr)
        for log in sorted(output.glob("*.log")):
            lines = [line for line in log.read_text(errors="replace").splitlines() if "render revision" not in line]
            for line in lines[-10:]:
                print(f"::error::{log.name}: {line}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
