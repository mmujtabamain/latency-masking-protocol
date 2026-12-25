#!/usr/bin/env python3
"""Milestone 0 gate: a reproducible server-only trace from three headless clients.

Runs the same seeded server-only trial twice. Passes when both runs generate identical onset
scripts per bot, every observer sees every onset, every snapshot-confirmed onset is applied by the
server, and the first-visible medians of the two runs agree within a tolerance.
"""

import argparse
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from analyze import analyze, load  # noqa: E402
from run import run_trial  # noqa: E402


def onset_scripts(directory):
    scripts = {}
    for path in sorted(Path(directory).glob("bot-*.jsonl")):
        events = load(path)
        seed = next(e["seed"] for e in events if e["ev"] == "start")
        scripts[seed] = [(e["seq"], e["dir"]) for e in events if e["ev"] == "gen"]
    return scripts


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--duration", type=float, default=8.0)
    parser.add_argument("--tolerance-ms", type=float, default=25.0)
    args = parser.parse_args()

    results, scripts = [], []
    for run in (1, 2):
        trial = run_trial(args.build, args.out / f"run-{run}", bots=3, seed=7, duration=args.duration)
        results.append(analyze(trial))
        scripts.append(onset_scripts(trial))

    problems = []
    if scripts[0] != scripts[1]:
        problems.append("onset scripts differ between runs")
    if not all(len(onsets) >= 3 for onsets in scripts[0].values()):
        problems.append("a bot generated fewer than three onsets")
    for result in results:
        if result["missing"]:
            problems.append(f"{result['trial']}: {result['missing']} onsets never became visible")
        if result["matched"] < 6:
            problems.append(f"{result['trial']}: only {result['matched']} observations")
        if result["visible_before_confirmation"]:
            problems.append(f"{result['trial']}: server-only display ran ahead of its snapshots")
    medians = [r["first_visible"]["median_ms"] for r in results]
    if None in medians or abs(medians[0] - medians[1]) > args.tolerance_ms:
        problems.append(f"first-visible medians differ: {medians}")

    for result in results:
        print(f"{result['trial']}: {result['matched']} observations, first visible {result['first_visible']}, "
              f"confirmation {result['confirmation']}, server apply {result['server_apply']}")
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1
    print("PASS: server-only baseline is reproducible")
    return 0


if __name__ == "__main__":
    sys.exit(main())
