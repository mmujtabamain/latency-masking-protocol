#!/usr/bin/env python3
"""Milestone 3 gate: bounded discovery forms direct routes over real ENet peer hosts.

Runs a headless server and four mutually interested bots (one joins late) in mesh and in random
selection. It passes when every pair ends with a route in both directions, the two directions of
a pair share one physical link, no client exceeds its caps, routes agree at both ends (A lists B
as outgoing exactly when B lists A as incoming), direct previews arrive (motion is visible before
the snapshot that confirms it), and every final display equals the authoritative positions.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from analyze import analyze, load  # noqa: E402
from run import run_trial  # noqa: E402

CAP_OUT, CAP_IN, CAP_PHYSICAL = 4, 4, 8


def last(events, name):
    return next((e for e in reversed(events) if e["ev"] == name), None)


def check_mode(build, out, mode, duration, problems):
    bots = 4
    trial = run_trial(build, out / mode, bots=bots, seed=5, duration=duration, mode=mode,
                      common=["--list-rate", "0"], start_delays=[0, 0, 0, 2.0])
    result = analyze(trial)
    print(f"{mode}: {result['matched']} observations, missing {result['missing']}, early {result['visible_before_confirmation']}, "
          f"first visible {result['first_visible']}")
    if result["missing"]:
        problems.append(f"{mode}: {result['missing']} onsets never became visible")
    if result["visible_before_confirmation"] < result["matched"] // 2:
        problems.append(f"{mode}: direct previews did not show motion before confirmation")

    # Bots stop one after another, so route tables are compared at a moment when all were connected:
    # the last periodic snapshot before the first bot began to leave.
    traces = {path.stem: load(path) for path in sorted(Path(trial).glob("bot-*.jsonl"))}
    first_final = min((last(ev, "final") or {"t": 0})["t"] for ev in traces.values()) - 900_000
    routes, ids = {}, {}
    for stem, events in traces.items():
        path = Path(stem)
        snapshots = [e for e in events if e["ev"] == "routes" and e["t"] <= first_final]
        join, end, final = last(events, "join"), last(events, "end"), last(events, "final")
        r = snapshots[-1] if snapshots else None
        if not (join and end and final and r):
            problems.append(f"{mode}: {path.stem} did not finish")
            continue
        me = join["id"]
        ids[path.stem] = me
        routes[me] = r
        out_to = {p for p, _ in r["out"]}
        in_from = {p for p, _ in r["in"]}
        print(f"  {path.stem} (player {me}): out {sorted(out_to)} in {sorted(in_from)} links {r['links']} "
              f"introductions {r['introductions']} probes {r['probe_ok']}/{r['probe_failed']} admissions {r['admissions']}")
        if len(out_to) > CAP_OUT or len(in_from) > CAP_IN or r["links"] > CAP_PHYSICAL:
            problems.append(f"{mode}: {path.stem} exceeds its caps")
        if r["hellos_rejected"]:
            problems.append(f"{mode}: {path.stem} rejected {r['hellos_rejected']} peer hellos")
        if end["unauthorized"]:
            problems.append(f"{mode}: {path.stem} received {end['unauthorized']} unauthorized previews")
        for remote in final["remote"]:
            _, shown_x, shown_y, auth_x, auth_y = remote
            if abs(shown_x - auth_x) > 0.05 or abs(shown_y - auth_y) > 0.05:
                problems.append(f"{mode}: {path.stem} shows player {remote[0]} at {shown_x},{shown_y} "
                                f"but the server has {auth_x},{auth_y}")
    players = sorted(routes)
    for a in players:
        out_a = {p for p, _ in routes[a]["out"]}
        partners = out_a | {p for p, _ in routes[a]["in"]}
        if routes[a]["links"] != len(partners):
            problems.append(f"{mode}: player {a} has {routes[a]['links']} links for {len(partners)} partners")
        for b in players:
            if a == b:
                continue
            if b not in out_a:
                problems.append(f"{mode}: no route {a} -> {b}")
            elif a not in {p for p, _ in routes[b]["in"]}:
                problems.append(f"{mode}: {a} routes to {b} but {b} does not know it")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--duration", type=float, default=9.0)
    args = parser.parse_args()
    problems = []
    results = {mode: check_mode(args.build, args.out, mode, args.duration, problems) for mode in ("mesh", "random")}
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1
    medians = ", ".join(f"{m} {r['first_visible']['median_ms']} ms" for m, r in results.items())
    print(f"PASS: discovery forms bounded, consistent direct routes over ENet ({medians})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
