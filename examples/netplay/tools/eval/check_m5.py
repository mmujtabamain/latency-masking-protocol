#!/usr/bin/env python3
"""Milestone 5 gate: adaptive selection recovers from slow, broken and changing direct paths.

All trials run two bots in adaptive mode with impairment injected beneath ENet.

- Slow peer (plan section 13): 10 ms per server leg, 150 ms direct. No route is ever held and
  nothing is shown before its confirmation.
- Broken then restored: 40 ms server legs, 3 ms direct; the direct path drops every datagram
  from 8 s to 20 s. Previews lead before the outage, stop during it (authority continues) and
  lead again once the route has been re-established.
- Changing conditions: 40 ms server legs; direct delay ramps 5 -> 60 -> 120 -> 200 ms and back.
  The route is dropped while the direct path is slower than the server's and selected again
  after the ramp-down, with bounded churn.

Every trial must end with each final display equal to the server's positions.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from analyze import analyze, load  # noqa: E402
from run import run_trial  # noqa: E402

S = 1_000_000


def last(events, name):
    return next((e for e in reversed(events) if e["ev"] == name), None)


def finals(trial, label, problems):
    result = {}
    for path in sorted(Path(trial).glob("bot-*.jsonl")):
        events = load(path)
        end, final = last(events, "end"), last(events, "final")
        if not end or not final:
            problems.append(f"{label}: {path.stem} did not finish")
            continue
        result[path.stem] = events
        if end["unauthorized"]:
            problems.append(f"{label}: {path.stem} received {end['unauthorized']} unauthorized previews")
        for remote in final["remote"]:
            _, sx, sy, ax, ay = remote
            if abs(sx - ax) > 0.05 or abs(sy - ay) > 0.05:
                problems.append(f"{label}: {path.stem} shows player {remote[0]} at {sx},{sy}, the server has {ax},{ay}")
    return result


def window(trial, lo, hi):
    return analyze(trial, window=(lo * S, hi * S))


def share(result):
    return result["visible_before_confirmation"] / result["matched"] if result["matched"] else 0.0


def describe(name, result):
    return (f"{name}: {result['visible_before_confirmation']}/{result['matched']} early, missing {result['missing']}, "
            f"first visible {result['first_visible']['median_ms']} ms")


def slow_peer(build, out, problems):
    trial = run_trial(build, out / "slow", bots=2, seed=11, duration=14, mode="adaptive",
                      server_args=["--impair", "server=10"], common=["--impair", "upstream=10", "--impair", "peer=150"])
    result = analyze(trial, warmup_us=3 * S)
    print("slow peer:", describe("all", result))
    if result["missing"]:
        problems.append(f"slow peer: {result['missing']} onsets never became visible")
    if result["visible_before_confirmation"]:
        problems.append("slow peer: motion shown before confirmation over a slower direct path")
    for name, events in finals(trial, "slow peer", problems).items():
        held = [e for e in events if e["ev"] == "routes" and e["out"]]
        if held:
            problems.append(f"slow peer: {name} held a route {held[-1]['out']} over the slow path")


def broken(build, out, problems):
    trial = run_trial(build, out / "broken", bots=2, seed=12, duration=66, mode="adaptive", extra_wait=10,
                      server_args=["--impair", "server=40"],
                      common=["--impair", "upstream=40", "--impair", "peer=3",
                              "--impair", "peer@8000=0/0/100", "--impair", "peer@20000=3"])
    before, during, after = window(trial, 4, 8), window(trial, 13, 20), window(trial, 56, 66)
    for name, r in (("before", before), ("outage", during), ("restored", after)):
        print("broken:", describe(name, r))
    if share(before) < 0.8:
        problems.append("broken: direct previews were not leading before the outage")
    if during["visible_before_confirmation"] or during["missing"] or not during["matched"]:
        problems.append("broken: movement during the outage was not shown through the server alone")
    if share(after) < 0.8 or after["missing"]:
        problems.append("broken: direct previews did not recover after the path was restored")
    finals(trial, "broken", problems)


RAMP = [(0, 5), (12000, 60), (16000, 120), (20000, 200), (30000, 120), (34000, 60), (38000, 5)]


def changing(build, out, problems):
    common = ["--impair", "upstream=40"]
    for start, delay in RAMP:
        common += ["--impair", f"peer@{start}={delay}" if start else f"peer={delay}"]
    trial = run_trial(build, out / "changing", bots=2, seed=13, duration=76, mode="adaptive", extra_wait=10,
                      server_args=["--impair", "server=40"], common=common)
    start, peak, end = window(trial, 4, 12), window(trial, 26, 30), window(trial, 66, 76)
    for name, r in (("5 ms", start), ("200 ms", peak), ("back to 5 ms", end)):
        print("changing:", describe(name, r))
    if share(start) < 0.8:
        problems.append("changing: direct previews were not leading at 5 ms")
    if peak["visible_before_confirmation"]:
        problems.append("changing: motion was shown early over a 200 ms direct path")
    if share(end) < 0.8 or end["missing"]:
        problems.append("changing: the direct route was not selected again after the ramp-down")
    for name, events in finals(trial, "changing", problems).items():
        routes = last(events, "routes")
        print(f"  {name}: demotions {routes['demotions']}, admissions {routes['admissions']}, probes {routes['probe_ok']}")
        peak_routes = [e for e in events if e["ev"] == "routes" and 27 * S <= e["t"] - events[0]["t"] <= 30 * S]
        if any(e["out"] for e in peak_routes):
            problems.append(f"changing: {name} still held a route at 200 ms")
        if routes["demotions"] > 3:
            problems.append(f"changing: {name} churned through {routes['demotions']} demotions")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    problems = []
    slow_peer(args.build, args.out, problems)
    broken(args.build, args.out, problems)
    changing(args.build, args.out, problems)
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1
    print("PASS: adaptive selection avoids a slow peer and recovers from broken and changing direct paths")
    return 0


if __name__ == "__main__":
    sys.exit(main())
