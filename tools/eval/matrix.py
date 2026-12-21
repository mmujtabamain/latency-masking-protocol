#!/usr/bin/env python3
"""Stage 2 evaluation matrix (plan section 13) on one machine, over loopback ENet.

Runs paired trials: every mode of a workload uses the same seed, script, server rate,
membership and impairment profile. Impairment is injected beneath ENet (seeded delay, jitter
and loss on datagrams), so retransmissions and RTT react as on a real path. Each trial's raw
traces stay in <out>/trials/<workload>/<mode>-<seed>/, and every summary is appended to
<out>/results.jsonl. tools/eval/report.py turns the results into the report.

Not covered here, and labelled as such in the report: two LAN hosts, Linux NetEm paths, frame
presentation (render submission is a 4 ms display proxy) and the 10 seeds x 60 s protocol of the
plan (the defaults below are smaller; pass --seeds and --duration to run the full protocol).
"""

import argparse
import json
import subprocess
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from analyze import analyze  # noqa: E402
from run import run_trial  # noqa: E402

ALL = ["server", "relay", "mesh", "random", "adaptive"]
CORE = ["server", "relay", "adaptive"]


def legs(server_ms, peer, extra_server="", extra_peer=""):
    """Server path (both legs) and direct path impairment specs."""
    return (["--impair", f"server={server_ms}{extra_server}"],
            ["--impair", f"upstream={server_ms}{extra_server}", "--impair", f"peer={peer}{extra_peer}"])


def workloads(duration):
    half = int(duration * 500)
    result = []

    def add(name, modes, server_args, common, note, controls=(), length=None, bots=3):
        result.append(dict(name=name, modes=modes, server_args=server_args, common=common, note=note,
                           controls=list(controls), duration=length or duration, bots=bots))

    add("fast_path", ALL, ["--impair", "server=90"],
        ["--impair", "upstream=80", "--impair", "peer=3"],
        "80 ms client to server, 90 ms server to client, 3 ms direct, mirrored", controls=CORE, bots=2)
    add("unimpaired", ALL, [], [], "loopback, no injected delay", controls=CORE)
    sa, ca = legs(10, 150)
    add("slow_peer", CORE, sa, ca, "10 ms per server leg, 150 ms direct", bots=2)
    sa, ca = legs(40, 3)
    add("midrun_loss", CORE, sa, ca + ["--impair", f"peer@{half}=0/0/100"],
        "40 ms server legs, 3 ms direct; direct path drops every datagram from half-time", bots=2)
    for jitter in (10, 30):
        sa, ca = legs(40, 3, extra_peer=f"/{jitter}")
        add(f"jitter_direct_{jitter}", CORE, sa, ca, f"40 ms server legs, 3 ms direct + {jitter} ms jitter")
        sa, ca = legs(40, 3, extra_server=f"/{jitter}")
        add(f"jitter_server_{jitter}", CORE, sa, ca, f"40 ms + {jitter} ms jitter server legs, 3 ms direct")
    for loss in (1, 5):
        sa, ca = legs(40, 3, extra_peer=f"/0/{loss}")
        add(f"loss_direct_{loss}", CORE, sa, ca, f"40 ms server legs, 3 ms direct with {loss}% loss")
        sa, ca = legs(40, 3, extra_server=f"/0/{loss}")
        add(f"loss_server_{loss}", CORE, sa, ca, f"40 ms server legs with {loss}% loss, 3 ms direct")
    return result


def summarize(trial, warmup_us):
    result = analyze(trial, warmup_us=warmup_us)
    result.pop("raw", None)
    raw = analyze(trial, warmup_us=warmup_us)["raw"]
    return result, raw


def record(out, entry):
    with (out / "results.jsonl").open("a") as f:
        f.write(json.dumps(entry) + "\n")


def run_matrix(build, out, seeds, duration, warmup, only):
    trials = out / "trials"
    for workload in workloads(duration):
        if only and workload["name"] not in only:
            continue
        runs = [(mode, "interpolated") for mode in workload["modes"]]
        runs += [(mode, "latest") for mode in workload["controls"]]
        for seed in seeds:
            for mode, render in runs:
                label = f"{mode}{'-latest' if render == 'latest' else ''}-{seed}"
                started = time.monotonic()
                try:
                    trial = run_trial(build, trials / workload["name"] / label, bots=workload["bots"], seed=seed,
                                      duration=workload["duration"], mode=mode, server_args=workload["server_args"],
                                      common=workload["common"] + ["--trace-previews", "1", "--render", render])
                    summary, raw = summarize(trial, warmup * 1_000_000)
                    entry = dict(workload=workload["name"], note=workload["note"], mode=mode, render=render, seed=seed,
                                 duration=workload["duration"], bots=workload["bots"], summary=summary, raw=raw)
                except Exception as error:  # a failed trial is reported, never silently dropped
                    entry = dict(workload=workload["name"], mode=mode, render=render, seed=seed, error=str(error))
                record(out, entry)
                state = entry.get("error") or f"first visible {entry['summary']['first_visible']['median_ms']} ms"
                print(f"{workload['name']:>18} {label:<22} {state}  ({time.monotonic() - started:.0f} s)", flush=True)


def run_budget(build, out, seeds, duration, warmup):
    """Budget sweep: outgoing = incoming cap in 1, 2, 4, 8 (16 equals 8 here: nine bots allow at most eight
    partners); physical cap and candidate pool scale to twice the directional cap."""
    trials = out / "trials" / "budget"
    sa, ca = legs(40, 3)
    for cap in (1, 2, 4, 8):
        for seed in seeds:
            label = f"cap{cap}-{seed}"
            try:
                trial = run_trial(build, trials / label, bots=9, seed=seed, duration=duration, mode="adaptive",
                                  server_args=sa, common=ca + ["--caps", str(cap), str(cap), "--trace-previews", "1"])
                summary, raw = summarize(trial, warmup * 1_000_000)
                entry = dict(workload="budget", mode="adaptive", render="interpolated", seed=seed, cap=cap,
                             duration=duration, bots=9, summary=summary, raw=raw)
            except Exception as error:
                entry = dict(workload="budget", mode="adaptive", seed=seed, cap=cap, error=str(error))
            record(out, entry)
            print(f"{'budget':>18} {label:<22} {entry.get('error') or entry['summary']['first_visible']}", flush=True)


RAMP = [(0, 5), (12000, 60), (16000, 120), (20000, 200), (30000, 120), (34000, 60), (38000, 5)]


def run_changing(build, out, seeds):
    """Direct delay ramps 5 -> 200 -> 5 ms over 40 ms server legs. Switching delay: from the step to
    200 ms until the route is gone, and from the return to 5 ms until a route is back. Churn:
    admissions and demotions per bot."""
    from analyze import load
    common = ["--impair", "upstream=40", "--trace-previews", "1"]
    for start, delay in RAMP:
        common += ["--impair", f"peer@{start}={delay}" if start else f"peer={delay}"]
    for seed in seeds:
        label = f"adaptive-{seed}"
        try:
            trial = run_trial(build, out / "trials" / "changing" / label, bots=2, seed=seed, duration=76, mode="adaptive",
                              extra_wait=10, server_args=["--impair", "server=40"], common=common)
            bots = []
            for path in sorted(Path(trial).glob("bot-*.jsonl")):
                events = load(path)
                origin = next(e["t"] for e in events if e["ev"] == "start")
                routes = [((e["t"] - origin) / 1e6, bool(e["out"])) for e in events if e["ev"] == "routes"]
                dropped = next((t for t, held in routes if t >= 20 and not held), None)
                restored = next((t for t, held in routes if t >= 38 and held), None)
                end = [e for e in events if e["ev"] == "routes"][-1]
                bots.append(dict(bot=path.stem, drop_after_s=round(dropped - 20, 1) if dropped else None,
                                 restore_after_s=round(restored - 38, 1) if restored else None,
                                 admissions=end["admissions"], demotions=end["demotions"]))
            entry = dict(workload="changing", mode="adaptive", seed=seed, bots=bots)
        except Exception as error:
            entry = dict(workload="changing", mode="adaptive", seed=seed, error=str(error))
        record(out, entry)
        print(f"{'changing':>18} {label:<22} {entry.get('error') or entry['bots']}", flush=True)


def run_spatial(build, out, seeds, duration):
    script = Path(__file__).resolve().parent / "check_m6.py"
    for seed in seeds[:1]:
        result = subprocess.run([sys.executable, str(script), str(build), str(out / "trials" / "spatial"),
                                 "--duration", str(duration)], capture_output=True, text=True)
        record(out, dict(workload="spatial", seed=seed, output=result.stdout.strip().splitlines(),
                         passed=result.returncode == 0))
        print(result.stdout, flush=True)


def run_scale(build, out):
    binary = Path(build) / "scale"
    lines = subprocess.run([str(binary)], capture_output=True, text=True, check=True).stdout.splitlines()
    for line in lines:
        record(out, dict(workload="scale", **json.loads(line)))
    print(f"scale: {len(lines)} populations", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--seeds", type=int, default=2, help="paired seeds per configuration")
    parser.add_argument("--duration", type=float, default=20.0, help="seconds per trial")
    parser.add_argument("--warmup", type=float, default=5.0)
    parser.add_argument("--only", nargs="*", help="workloads to run (matrix names, budget, spatial, scale, changing)")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    seeds = list(range(1, args.seeds + 1))
    only = set(args.only or [])
    (args.out / "config.json").write_text(json.dumps(dict(seeds=seeds, duration=args.duration, warmup=args.warmup,
                                                          revision=subprocess.run(["git", "rev-parse", "HEAD"],
                                                                                  capture_output=True, text=True).stdout.strip()),
                                                     indent=2))
    special = {"budget", "spatial", "scale", "changing"}
    if not only or "scale" in only:
        run_scale(args.build, args.out)
    if not only or only - special:
        run_matrix(args.build, args.out, seeds, args.duration, args.warmup, only - special)
    if not only or "changing" in only:
        run_changing(args.build, args.out, seeds)
    if not only or "budget" in only:
        run_budget(args.build, args.out, seeds, args.duration, args.warmup)
    if not only or "spatial" in only:
        run_spatial(args.build, args.out, seeds, max(args.duration, 20.0))
    return 0


if __name__ == "__main__":
    sys.exit(main())
