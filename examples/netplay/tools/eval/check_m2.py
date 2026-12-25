#!/usr/bin/env python3
"""Milestone 2 gate: server-only and server-relayed movement modes work end to end.

For each mode it runs a headless server, three bots that move, and a fourth bot that joins
late. It passes when every motion onset becomes visible at every observer, server-only never
shows motion before its snapshot, relay mode shows it earlier, every bot's final display equals
the authoritative positions, snapshot coverage is consistent with each bot's acknowledgement
and never moves backwards, server-only receives no relayed previews and relay clients receive
relayed previews.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from analyze import analyze, load  # noqa: E402
from run import run_trial  # noqa: E402


def finals(trial):
    result = {}
    for path in sorted(Path(trial).glob("bot-*.jsonl")):
        events = load(path)
        end = next((e for e in events if e["ev"] == "end"), None)
        final = next((e for e in events if e["ev"] == "final"), None)
        result[path.stem] = (events, end, final)
    return result


def check_coverage(name, events, end, problems, mode):
    """Snapshot coverage is per-publisher monotonic and matches this bot's own ack."""
    last = {}
    checked = 0
    self_id = end.get("id") if end else None
    for event in events:
        if event["ev"] != "snap" or "cov" not in event:
            continue
        cov = dict(event["cov"])
        if self_id in cov and cov[self_id] != event["ack"]:
            problems.append(f"{mode}: {name} snapshot ack {event['ack']} differs from its coverage {cov[self_id]}")
        for publisher, value in cov.items():
            if value < last.get(publisher, 0):
                problems.append(f"{mode}: {name} coverage for player {publisher} went backwards "
                                f"({last[publisher]} -> {value})")
            last[publisher] = value
            checked += 1
    if not checked:
        problems.append(f"{mode}: {name} traced no snapshot coverage")


def check_mode(build, out, mode, duration, problems):
    trial = run_trial(build, out / mode, bots=4, seed=3, duration=duration, mode=mode,
                      common=["--trace-previews", "1"], start_delays=[0, 0, 0, 3.0])
    result = analyze(trial)
    print(f"{mode}: {result['matched']} observations, missing {result['missing']}, early {result['visible_before_confirmation']}, "
          f"first visible {result['first_visible']}, confirmation {result['confirmation']}")
    if not result["matched"]:
        problems.append(f"{mode}: no motion onset became visible")
    if result["missing"]:
        problems.append(f"{mode}: {result['missing']} onsets never became visible")
    if mode == "server" and result["visible_before_confirmation"]:
        problems.append("server: motion shown before its snapshot")
    if mode == "relay" and result["visible_before_confirmation"] < result["matched"] // 2:
        problems.append("relay: previews did not show motion before confirmation")

    ends = finals(trial)
    if len(ends) != 4:
        problems.append(f"{mode}: expected 4 bot traces, found {len(ends)}")
    for name, (events, end, final) in sorted(ends.items()):
        if end is None or final is None:
            problems.append(f"{mode}: {name} did not finish")
            continue
        for remote in final["remote"]:
            _, shown_x, shown_y, auth_x, auth_y = remote
            if abs(shown_x - auth_x) > 0.05 or abs(shown_y - auth_y) > 0.05:
                problems.append(f"{mode}: {name} shows player {remote[0]} at {shown_x},{shown_y} "
                                f"but the server has {auth_x},{auth_y}")
        if end["unauthorized"]:
            problems.append(f"{mode}: {name} received {end['unauthorized']} unauthorized previews")
        if mode == "relay" and name != "bot-4" and end["relayed"] == 0:
            problems.append(f"relay: {name} received no relayed previews")
        if mode == "server" and end["relayed"]:
            problems.append(f"server: {name} received relayed previews")
        check_coverage(name, events, end, problems, mode)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--duration", type=float, default=7.0)
    args = parser.parse_args()
    problems = []
    server = check_mode(args.build, args.out, "server", args.duration, problems)
    relay = check_mode(args.build, args.out, "relay", args.duration, problems)
    s, r = server["first_visible"]["median_ms"], relay["first_visible"]["median_ms"]
    if s is None or r is None or r >= s - 20:
        problems.append(f"relay first-visible median {r} ms is not clearly below server-only {s} ms")
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1
    print(f"PASS: server-only ({s} ms) and relay ({r} ms) work end to end")
    return 0


if __name__ == "__main__":
    sys.exit(main())
