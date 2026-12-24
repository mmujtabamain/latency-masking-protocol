#!/usr/bin/env python3
"""Milestone 4 gate: direct delivery masks a slow server path and falls back cleanly.

Fast path (plan section 13): 80 ms client -> server, 90 ms server -> client and 3 ms between the
two clients, mirrored, injected beneath ENet. Server-only, server-relayed preview and direct
previews (random selection) run the same seeded workload. Passes when direct previews show
motion far earlier than the relay baseline, almost every onset is visible before its snapshot,
nothing is missing, no preview is unauthorized and every final display equals the server.

Mid-run loss: the direct path drops every datagram from 7 s on while both server paths stay up.
Passes when movement stays visible through the server after the outage (no missing onsets),
the stale route is retired, the display fell back to interpolation, and the final display
still equals the server.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from analyze import analyze, load  # noqa: E402
from run import run_trial  # noqa: E402

FAST = dict(server_args=["--impair", "server=90"], common=["--impair", "upstream=80", "--impair", "peer=3"])
WARMUP_US = 4_000_000


def last(events, name):
    return next((e for e in reversed(events) if e["ev"] == name), None)


def check_final(trial, label, problems):
    ends = {}
    for path in sorted(Path(trial).glob("bot-*.jsonl")):
        events = load(path)
        end, final = last(events, "end"), last(events, "final")
        if not end or not final:
            problems.append(f"{label}: {path.stem} did not finish")
            continue
        ends[path.stem] = (end, last(events, "routes"))
        if end["unauthorized"]:
            problems.append(f"{label}: {path.stem} received {end['unauthorized']} unauthorized previews")
        for remote in final["remote"]:
            _, shown_x, shown_y, auth_x, auth_y = remote
            if abs(shown_x - auth_x) > 0.05 or abs(shown_y - auth_y) > 0.05:
                problems.append(f"{label}: {path.stem} shows player {remote[0]} at {shown_x},{shown_y} "
                                f"but the server has {auth_x},{auth_y}")
    return ends


def fast_path(build, out, duration, problems):
    results = {}
    for mode in ("server", "relay", "random"):
        trial = run_trial(build, out / f"fast-{mode}", bots=2, seed=4, duration=duration, mode=mode, **FAST)
        result = analyze(trial, warmup_us=WARMUP_US)
        results[mode] = result
        print(f"fast path, {mode}: {result['matched']} onsets, missing {result['missing']}, "
              f"early {result['visible_before_confirmation']}, first visible {result['first_visible']}, "
              f"confirmation {result['confirmation']}")
        if result["missing"] or not result["matched"]:
            problems.append(f"fast path, {mode}: {result['missing']} of {result['matched'] + result['missing']} onsets never became visible")
        check_final(trial, f"fast path, {mode}", problems)
    direct, relay, server = (results[m]["first_visible"]["median_ms"] for m in ("random", "relay", "server"))
    if direct is None or relay is None or direct > relay - 100:
        problems.append(f"fast path: direct median {direct} ms is not clearly below the relay baseline {relay} ms")
    early = results["random"]["visible_before_confirmation"]
    if early < 0.9 * results["random"]["matched"]:
        problems.append(f"fast path: only {early} of {results['random']['matched']} onsets were shown before confirmation")
    return server, relay, direct


def midrun_loss(build, out, duration, problems):
    trial = run_trial(build, out / "midrun-loss", bots=2, seed=6, duration=duration, mode="random",
                      common=["--impair", "peer@7000=0/0/100"])
    before = analyze(trial, warmup_us=WARMUP_US, window=(0, 7_000_000))
    after = analyze(trial, window=(13_000_000, 1e12))
    print(f"mid-run loss: before {before['first_visible']} early {before['visible_before_confirmation']}/{before['matched']}; "
          f"after {after['first_visible']} early {after['visible_before_confirmation']}/{after['matched']}, missing {after['missing']}")
    if before["visible_before_confirmation"] < 0.8 * max(before["matched"], 1):
        problems.append("mid-run loss: direct previews were not active before the outage")
    if after["missing"] or not after["matched"]:
        problems.append(f"mid-run loss: {after['missing']} onsets after the outage never became visible")
    if after["visible_before_confirmation"]:
        problems.append("mid-run loss: motion was shown before confirmation with the direct path down")
    ends = check_final(trial, "mid-run loss", problems)
    for name, (end, routes) in ends.items():
        if routes and routes["out"]:
            problems.append(f"mid-run loss: {name} still holds routes {routes['out']} over the dead path")
        if not end["fallbacks"]:
            problems.append(f"mid-run loss: {name} never fell back to interpolation")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--duration", type=float, default=14.0)
    args = parser.parse_args()
    problems = []
    server, relay, direct = fast_path(args.build, args.out, args.duration, problems)
    midrun_loss(args.build, args.out, 20.0, problems)
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1
    print(f"PASS: fast path first-visible medians server-only {server} ms, relay {relay} ms, direct {direct} ms; "
          "the direct path falls back cleanly after a mid-run outage")
    return 0


if __name__ == "__main__":
    sys.exit(main())
