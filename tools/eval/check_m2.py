#!/usr/bin/env python3
"""Milestone 2 gate: server-only and server-relayed preview modes work end to end on wire v3.

For each mode it runs a headless server, three bots that move and append to the generic list,
and a fourth bot that joins late. It passes when every motion onset becomes visible at every
observer, server-only never shows motion before its snapshot, relay mode shows it earlier, every
bot's final display equals the authoritative positions, and every subscriber ends with the same
generic list (including the late joiner, through a baseline).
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
        result[path.stem] = (end, final)
    return result


def check_mode(build, out, mode, duration, problems):
    trial = run_trial(build, out / mode, bots=4, seed=3, duration=duration, mode=mode,
                      common=["--list-rate", "0"], bot_args=[["--list-rate", "20"]] * 3 + [[]],
                      start_delays=[0, 0, 0, 3.0])
    result = analyze(trial)
    print(f"{mode}: {result['matched']} observations, missing {result['missing']}, early {result['visible_before_confirmation']}, "
          f"first visible {result['first_visible']}, confirmation {result['confirmation']}")
    if result["missing"]:
        problems.append(f"{mode}: {result['missing']} onsets never became visible")
    if mode == "server" and result["visible_before_confirmation"]:
        problems.append("server: motion shown before its snapshot")
    if mode == "relay" and result["visible_before_confirmation"] < result["matched"] // 2:
        problems.append("relay: previews did not show motion before confirmation")

    ends = finals(trial)
    published = 0
    counts, hashes = {}, {}
    for name, (end, final) in ends.items():
        if end is None or final is None:
            problems.append(f"{mode}: {name} did not finish")
            continue
        published += end["list_published"]
        counts[name] = end["list_count"]
        hashes[name] = end["list_hash"]
        for remote in final["remote"]:
            _, shown_x, shown_y, auth_x, auth_y = remote
            if abs(shown_x - auth_x) > 0.05 or abs(shown_y - auth_y) > 0.05:
                problems.append(f"{mode}: {name} shows player {remote[0]} at {shown_x},{shown_y} "
                                f"but the server has {auth_x},{auth_y}")
        if mode == "relay" and name != "bot-4" and end["relayed"] == 0:
            problems.append(f"relay: {name} received no relayed previews")
        if mode == "server" and end["relayed"]:
            problems.append(f"server: {name} received relayed previews")
    early = ["bot-1", "bot-2", "bot-3", "bot-4"]
    if published == 0:
        problems.append(f"{mode}: no list entries were published")
    for name, count in counts.items():
        if count != published:
            problems.append(f"{mode}: {name} has {count} list entries, {published} were published")
    if len({hashes[n] for n in early if n in hashes}) != 1:
        problems.append(f"{mode}: subscribers disagree on the list contents")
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
    print(f"PASS: server-only ({s} ms) and relay ({r} ms) work end to end on wire v3")
    return 0


if __name__ == "__main__":
    sys.exit(main())
