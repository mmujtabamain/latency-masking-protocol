#!/usr/bin/env python3
"""Run one LMP trial: a headless server and several headless bots on this machine.

Every process writes a JSON-lines trace on the shared monotonic clock into the trial directory.
"""

import argparse
import json
import os
import socket
import subprocess
import sys
import time
from pathlib import Path

SUFFIX = ".exe" if sys.platform == "win32" else ""


def free_port():
    with socket.socket(type=socket.SOCK_DGRAM) as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


def wait_for_text(path, text, process, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError(f"{path.name}: process exited with {process.returncode}")
        if path.exists() and text in path.read_text(errors="replace"):
            return
        time.sleep(0.05)
    raise TimeoutError(f"timed out waiting for {text!r} in {path}")


OVERFLOW_TEXT = "Impairment stage discarded"


def impairment_overflow(out):
    """Names the processes of a trial whose impairment stage overflowed, from their logs and traces."""
    found = []
    for log in sorted(Path(out).glob("*.log")):
        if OVERFLOW_TEXT in log.read_text(errors="replace"):
            found.append(log.stem)
    for trace in sorted(Path(out).glob("bot-*.jsonl")):
        if trace.stem in found:
            continue
        for line in trace.read_text(errors="replace").splitlines():
            if '"ev":"end"' in line and json.loads(line).get("impair_overflow", 0) > 0:
                found.append(trace.stem)
    return found


def run_trial(build, out, bots=3, seed=1, duration=8.0, mode="server", script="onsets",
              server_args=(), bot_args=None, stagger=0.2, extra_wait=6.0, common=(), start_delays=None,
              modes=None, env=None, peer_ports=False):
    """Start a server and `bots` bots; return the trial directory once every bot has finished.

    bot_args: optional list (one entry per bot) of extra argument lists.
    common: arguments every bot gets. start_delays: seconds to wait before starting each bot
    (late joiners). modes: optional per-bot delivery modes overriding `mode`.
    peer_ports: give every bot a fixed peer-host port, substituted for "{peer<n>}" (1-based) in
    bot arguments, so impairment rules can name one destination.
    """
    build, out = Path(build).resolve(), Path(out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    for stale in out.glob("*.jsonl"):
        stale.unlink()
    port = free_port()
    ports = [free_port() for _ in range(bots)] if peer_ports else []

    def expand(args):
        result = []
        for arg in args:
            for n, value in enumerate(ports, start=1):
                arg = arg.replace(f"{{peer{n}}}", str(value))
            result.append(arg)
        return result

    config = {"bots": bots, "seed": seed, "duration": duration, "mode": mode, "script": script,
              "server_args": list(server_args), "bot_args": bot_args, "common": list(common),
              "start_delays": start_delays, "modes": modes, "port": port, "peer_ports": ports}
    (out / "config.json").write_text(json.dumps(config, indent=2))
    server_log = out / "server.log"
    with server_log.open("wb") as log:
        server = subprocess.Popen([str(build / f"server{SUFFIX}"), "--headless", "--port", str(port),
                                   "--trace", str(out / "server.jsonl"), *server_args],
                                  stdout=log, stderr=subprocess.STDOUT)
    try:
        wait_for_text(server_log, "ENet listening", server)
        processes = []
        started = time.monotonic()
        order = sorted(range(bots), key=lambda i: (start_delays[i] if start_delays else 0, i))
        launched = {}
        for index in order:
            if start_delays:
                wait = started + start_delays[index] - time.monotonic()
                if wait > 0:
                    time.sleep(wait)
            extra = expand(bot_args[index]) if bot_args else []
            if ports:
                extra += ["--peer-port", str(ports[index])]
            bot_mode = modes[index] if modes else mode
            log = (out / f"bot-{index + 1}.log").open("wb")
            launched[index] = (subprocess.Popen(
                [str(build / f"bot{SUFFIX}"), "--port", str(port), "--seed", str(seed * 1000 + index + 1),
                 "--duration", str(duration), "--script", script, "--mode", bot_mode,
                 "--trace", str(out / f"bot-{index + 1}.jsonl"), *expand(common), *extra],
                stdout=log, stderr=subprocess.STDOUT, env=env), log)
            time.sleep(stagger)
        processes = [launched[i] for i in range(bots)]
        failures = []
        for index, (process, log) in enumerate(processes):
            try:
                code = process.wait(timeout=duration + extra_wait + 10)
            except subprocess.TimeoutExpired:
                process.kill()
                code = "timeout"
            log.close()
            if code != 0:
                failures.append(f"bot-{index + 1} exited with {code}")
        if server.poll() is not None:
            failures.append(f"server exited early with {server.returncode}")
        overflowed = impairment_overflow(out)
        if overflowed:
            failures.append("impairment stage discarded datagrams it could not delay (" + ", ".join(overflowed)
                            + "): the trial's loss is not the configured loss")
        if failures:
            raise RuntimeError("; ".join(failures))
    finally:
        if server.poll() is None:
            server.terminate()
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server.kill()
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--bots", type=int, default=3)
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--duration", type=float, default=8.0)
    parser.add_argument("--mode", default="server")
    parser.add_argument("--script", default="onsets")
    args = parser.parse_args()
    run_trial(args.build, args.out, args.bots, args.seed, args.duration, args.mode, args.script)
    print(f"trial written to {args.out}")


if __name__ == "__main__":
    main()
