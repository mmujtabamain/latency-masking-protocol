#!/usr/bin/env python3
"""Milestone 7 gate: the evaluation is reproducible and its report discloses its limits.

1. Runs the fast-path workload twice with the same seed in every mode. The seeded workload
   must be identical (same onsets per bot) and the first-visible medians must agree within
   15% or 3 ms, whichever is larger.
2. Generates the report from that run and checks it states medians and p95, bandwidth by
   path, paired savings against both baselines and the limits section.
3. Runs the discovery scale harness and checks that no request exceeded 4q draws.
"""

import argparse
import json
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent


def run(build, out):
    subprocess.run([sys.executable, str(HERE / "matrix.py"), str(build), str(out), "--seeds", "1", "--duration", "10",
                    "--warmup", "3", "--only", "fast_path", "scale"], check=True, capture_output=True, text=True)
    entries = [json.loads(line) for line in (out / "results.jsonl").read_text().splitlines()]
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    problems = []
    runs = []
    for attempt in ("a", "b"):
        out = args.out / attempt
        if (out / "results.jsonl").exists():
            (out / "results.jsonl").unlink()
        runs.append(run(args.build, out))
    first = {(e["mode"], e["render"]): e for e in runs[0] if e["workload"] == "fast_path"}
    second = {(e["mode"], e["render"]): e for e in runs[1] if e["workload"] == "fast_path"}
    if len(first) != 8 or set(first) != set(second):
        problems.append(f"expected 8 fast-path runs per attempt, got {len(first)} and {len(second)}")
    for key, a in first.items():
        b = second.get(key)
        if not b or "error" in a or "error" in b:
            problems.append(f"{key}: a trial failed ({a.get('error') or (b or {}).get('error')})")
            continue
        onsets_a = [x["onsets"] for x in a["summary"]["bots"]]
        onsets_b = [x["onsets"] for x in b["summary"]["bots"]]
        if onsets_a != onsets_b:
            problems.append(f"{key}: the seeded workload differed ({onsets_a} vs {onsets_b} onsets)")
        ma, mb = a["summary"]["first_visible"]["median_ms"], b["summary"]["first_visible"]["median_ms"]
        if ma is None or mb is None or abs(ma - mb) > max(3.0, 0.15 * max(ma, mb)):
            problems.append(f"{key}: first-visible medians {ma} and {mb} ms do not agree")
        print(f"{key[0]:>9} {key[1]:<12} first visible {ma} / {mb} ms, onsets {onsets_a}")
    scale = [e for e in runs[0] if e["workload"] == "scale"]
    if len(scale) != 20:
        problems.append(f"expected 20 scale records, got {len(scale)}")
    for e in scale:
        if e["max_draws"] > 4 * e["requested"]:
            problems.append(f"scale {e['sessions']} {e['shape']}: {e['max_draws']} draws exceed 4q")
    report = args.out / "report.md"
    subprocess.run([sys.executable, str(HERE / "report.py"), str(args.out / "a"), str(report)], check=True,
                   capture_output=True)
    text = report.read_text()
    for needle in ("First visible median / p95", "Upstream sent (B/s)", "Peer sent (B/s)",
                   "over Server-relayed preview", "over Server-only", "## Limits and what was not observed",
                   "## Discovery scale"):
        if needle not in text:
            problems.append(f"report lacks {needle!r}")
    if problems:
        for problem in problems:
            print(f"FAIL: {problem}")
        return 1
    print("PASS: paired fast-path trials reproduce, scale stays within 4q draws, and the report discloses its limits")
    return 0


if __name__ == "__main__":
    sys.exit(main())
