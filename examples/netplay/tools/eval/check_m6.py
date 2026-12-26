#!/usr/bin/env python3
"""Milestone 6 gate: spatial interests over ENet.

The server derives every player's cell from its confirmed box center (25 cells of 200 x 200),
moves its movement publication to that cell and subscribes it to the 3 x 3 cells around it.
Six bots wander continuously (40 ms server legs, 3 ms direct) in random and adaptive selection.

Passes when, for every bot:
- no movement preview arrives from a publisher outside its neighbourhood (judged against the
  bot's latest snapshot, outside a 300 ms grace around either player's cell change),
- no preview is refused as unauthorized (in-flight previews on a just-retired grant are counted
  apart as stale and never applied),
- the final display equals the server's positions;
and overall direct previews flowed, players crossed cells and routes survived crossings by
grant transfer. Preview-off time per crossing and the transfer rate are reported.

Stale previews on resubscription are covered by lmp_test_discovery
(no_stale_preview_survives_a_resubscription) and subscriber-filtered canonical delivery by
canonical_delivery_is_filtered_by_subscription.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from analyze import load  # noqa: E402
from run import run_trial  # noqa: E402


def last(events, name):
    return next((e for e in reversed(events) if e["ev"] == name), None)


def check_mode(build, out, mode, duration, problems):
    trial = run_trial(build, out / mode, bots=6, seed=21, duration=duration, mode=mode, script="continuous",
                      server_args=["--spatial", "--impair", "server=40"],
                      common=["--spatial", "1", "--impair", "upstream=40", "--impair", "peer=3"])
    server = load(Path(trial) / "server.jsonl")
    crossings = sum(1 for e in server if e["ev"] == "cell" and e["from"] >= 0)
    totals = dict(relevant=0, irrelevant=0, transfers=0, stale=0, off=[], off_max=0)
    for path in sorted(Path(trial).glob("bot-*.jsonl")):
        events = load(path)
        end, final = last(events, "end"), last(events, "final")
        if not end or not final:
            problems.append(f"{mode}: {path.stem} did not finish")
            continue
        totals["relevant"] += end["relevant"]
        totals["irrelevant"] += end["irrelevant"]
        totals["transfers"] += end["transfers"]
        totals["stale"] += end["stale_previews"]
        if end["transfer_off_us"] >= 0:
            totals["off"].append(end["transfer_off_us"])
        totals["off_max"] = max(totals["off_max"], end["transfer_off_max_us"])
        if end["irrelevant"]:
            first = next(e for e in events if e["ev"] == "irrelevant")
            problems.append(f"{mode}: {path.stem} received {end['irrelevant']} previews from irrelevant cells, e.g. {first}")
        if end["unauthorized"]:
            problems.append(f"{mode}: {path.stem} refused {end['unauthorized']} unauthorized previews")
        for remote in final["remote"]:
            _, sx, sy, ax, ay = remote
            if abs(sx - ax) > 0.05 or abs(sy - ay) > 0.05:
                problems.append(f"{mode}: {path.stem} shows player {remote[0]} at {sx},{sy}, the server has {ax},{ay}")
    off = round(sum(totals["off"]) / len(totals["off"]) / 1000, 1) if totals["off"] else None
    print(f"{mode}: {crossings} cell crossings ({crossings / duration:.1f}/s), {totals['transfers']} grant transfers "
          f"({totals['transfers'] / duration:.1f}/s), preview-off per transfer mean {off} ms, max {totals['off_max'] / 1000:.1f} ms; "
          f"previews judged relevant {totals['relevant']}, irrelevant {totals['irrelevant']}, stale {totals['stale']}")
    if not crossings:
        problems.append(f"{mode}: no player crossed a cell")
    if not totals["relevant"]:
        problems.append(f"{mode}: no direct preview flowed between neighbouring cells")
    if not totals["transfers"]:
        problems.append(f"{mode}: no route survived a crossing by grant transfer")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--duration", type=float, default=30.0)
    args = parser.parse_args()
    problems = []
    for mode in ("random", "adaptive"):
        check_mode(args.build, args.out, mode, args.duration, problems)
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1
    print("PASS: spatial interests deliver previews only within neighbouring cells and routes survive crossings")
    return 0


if __name__ == "__main__":
    sys.exit(main())
