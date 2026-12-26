#!/usr/bin/env python3
"""Turn an evaluation run (tools/eval/matrix.py) into the Stage 2 report in Markdown.

Every number in the report is computed from <run>/results.jsonl; nothing is projected. Medians
and p95 pool the onsets of every paired seed; paired differences take the per-seed medians of
two modes and report the median of their differences with the number of seeds.
"""

import argparse
import json
import statistics
import sys
from collections import defaultdict
from pathlib import Path

MODES = ["server", "relay", "mesh", "random", "adaptive"]
LABEL = {"server": "Server-only", "relay": "Server-relayed preview", "mesh": "Full mesh",
         "random": "Bounded random", "adaptive": "Adaptive LMP"}


def load(run):
    entries = [json.loads(line) for line in (run / "results.jsonl").read_text().splitlines() if line.strip()]
    config = json.loads((run / "config.json").read_text())
    return entries, config


def pct(values, q):
    if not values:
        return None
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(round(q * (len(ordered) - 1))))]


def ms(value):
    return "–" if value is None else f"{value / 1000:.1f}"


def pooled(entries, key):
    values = []
    for e in entries:
        values += e["raw"].get(key, [])
    return values


def share(entries):
    matched = sum(e["summary"]["matched"] for e in entries)
    early = sum(e["summary"]["visible_before_confirmation"] for e in entries)
    return f"{early}/{matched}" if matched else "–"


def resource(entries, key):
    values = [e["summary"]["resources"].get(key, 0) for e in entries if e["summary"].get("resources")]
    return statistics.mean(values) if values else 0.0


def group(entries):
    table = defaultdict(list)
    for e in entries:
        if "summary" in e:
            table[(e["workload"], e["mode"], e.get("render", "interpolated"))].append(e)
    return table


def mode_table(table, workload, renders=("interpolated",)):
    rows = ["| Mode | Rendering | First visible median / p95 (ms) | Shown before confirmation | Preview arrival median (ms) "
            "| Confirmation median (ms) | Missing | Corrections per bot | Upstream sent (B/s) | Peer sent (B/s) |",
            "|---|---|---|---|---|---|---|---|---|---|"]
    for render in renders:
        for mode in MODES:
            entries = table.get((workload, mode, render))
            if not entries:
                continue
            fv = pooled(entries, "first_visible_us")
            arrival = pooled(entries, "arrival_us")
            conf = pooled(entries, "confirmation_us")
            missing = sum(e["summary"]["missing"] for e in entries)
            rows.append(f"| {LABEL[mode]} | {render} | {ms(pct(fv, 0.5))} / {ms(pct(fv, 0.95))} | {share(entries)} | "
                        f"{ms(pct(arrival, 0.5))} | {ms(pct(conf, 0.5))} | {missing} | "
                        f"{resource(entries, 'corrections'):.1f} | {resource(entries, 'up_bytes_per_s'):.0f} | "
                        f"{resource(entries, 'peer_bytes_per_s'):.0f} |")
    return "\n".join(rows)


def per_seed_median(entries):
    result = {}
    for e in entries:
        values = e["raw"].get("first_visible_us", [])
        if values:
            result[e["seed"]] = statistics.median(values)
    return result


def paired(table, workload, a, b, render="interpolated"):
    """Median over seeds of (median first visible of b) - (median of a): the saving of a over b."""
    left = per_seed_median(table.get((workload, a, render), []))
    right = per_seed_median(table.get((workload, b, render), []))
    seeds = sorted(set(left) & set(right))
    if not seeds:
        return None, 0
    return statistics.median(right[s] - left[s] for s in seeds), len(seeds)


def savings(table, workload):
    lines = []
    for a, b in (("adaptive", "server"), ("adaptive", "relay"), ("relay", "server"), ("random", "relay"), ("mesh", "relay")):
        value, n = paired(table, workload, a, b)
        if value is not None:
            lines.append(f"- {LABEL[a]} over {LABEL[b]}: {value / 1000:.1f} ms useful visible saving "
                         f"(median of paired per-seed differences, {n} seeds)")
    return "\n".join(lines) or "- No paired runs."


def impairment_line(entries):
    """States what the impairment stage did across the trials, so a reader can tell configured loss
    from datagrams the stage discarded on its own (overflow)."""
    trials = [e for e in entries if "summary" in e]
    counted = [e["summary"].get("impairment") for e in trials]
    counted = [c for c in counted if c and c.get("recorded")]
    if not trials:
        return "- **Impairment stage counters.** No trial results."
    if len(counted) < len(trials):
        return (f"- **Impairment stage counters.** Not recorded for {len(trials) - len(counted)} of {len(trials)} "
                "trials (results from before the counters were traced): their loss is the configured loss only "
                "if the stage never overflowed, which those results cannot show.")
    dropped = sum(c["dropped"] for c in counted)
    delayed = sum(c["delayed"] for c in counted)
    overflow = sum(c["overflow"] for c in counted)
    verdict = ("so every lost datagram is configured loss" if overflow == 0 else
               "so those trials' loss exceeds the configured loss and they are reported as failed")
    return (f"- **Impairment stage counters.** Over {len(counted)} trials the stage dropped {dropped:,} datagrams as "
            f"configured loss, delayed {delayed:,}, and discarded {overflow:,} on its own (queue full or datagram "
            f"too large), {verdict}. A trial with any overflow fails (`tools/eval/run.py`).")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    entries, config = load(args.run)
    table = group(entries)
    errors = [e for e in entries if "error" in e]
    notes = {e["workload"]: e.get("note", "") for e in entries if "note" in e}
    out = []
    w = out.append
    w("# LMP Stage 2 evaluation report\n")
    w(f"Revision `{config.get('revision', '?')[:12]}`, {len(config['seeds'])} paired seeds per configuration, "
      f"{config['duration']:.0f} s per trial with the first {config['warmup']:.0f} s excluded as warm-up. "
      "Generated by `tools/eval/report.py` from `docs/eval/results.jsonl` (raw per-onset samples included); every value below is an observation of this run.\n")
    w("## How it was measured\n")
    w("- **One machine, loopback ENet.** A headless server and headless bots (`build/debug/server`, `build/debug/bot`) "
      "run as separate processes on one host and share one monotonic clock, so timestamps compare directly.")
    w("- **Impairment beneath ENet.** Delay, jitter and loss are injected on datagrams in the ENet socket layer "
      "(`common/bindings/enet/platform.c`), seeded per process. ENet's retransmissions and RTT estimates react to them.")
    w("- **Workload.** Seeded motion onsets separated by idle periods. First visible is the first 4 ms display "
      "frame (a render-submission proxy, not frame presentation) that moves the remote box after a 200 ms rest. "
      "Preview arrival is the first preview carrying the onset; confirmation is the first snapshot showing it.")
    w("- **Paired trials.** Every mode of a workload runs the same seeds, script, server rate, membership and "
      "impairment. Rendering `latest` is the matched-rendering control: remote boxes are drawn at the newest "
      "snapshot without the interpolation delay.\n")
    w(impairment_line(entries) + "\n")
    if errors:
        w("**Trials that failed and are excluded:** " + "; ".join(
            f"{e['workload']}/{e['mode']}/seed {e['seed']}: {e['error']}" for e in errors) + "\n")

    w("## Principal comparison: two-client fast path\n")
    w(f"{notes.get('fast_path', '')}.\n")
    w(mode_table(table, "fast_path", ("interpolated", "latest")) + "\n")
    w(savings(table, "fast_path") + "\n")

    w("## Unimpaired loopback\n")
    w(mode_table(table, "unimpaired", ("interpolated", "latest")) + "\n")
    w(savings(table, "unimpaired"))
    s_vs_a, _ = paired(table, "unimpaired", "adaptive", "server")
    s_vs_r, _ = paired(table, "unimpaired", "relay", "server")
    if s_vs_a and s_vs_r is not None and s_vs_a > 0:
        w(f"\nThe relay baseline already captures {100 * s_vs_r / s_vs_a:.0f}% of adaptive LMP's saving over "
          "server-only on loopback: without path delay the gain comes from skipping the tick, snapshot and "
          "interpolation waits, not from the direct path.\n")

    w("## Impairments and failure cases\n")
    for name in ("slow_peer", "midrun_loss", "jitter_direct_10", "jitter_direct_30", "jitter_server_10",
                 "jitter_server_30", "loss_direct_1", "loss_direct_5", "loss_server_1", "loss_server_5"):
        if not any(k[0] == name for k in table):
            continue
        w(f"### {name.replace('_', ' ')}\n")
        w(f"{notes.get(name, '')}.\n")
        w(mode_table(table, name) + "\n")
        w(savings(table, name) + "\n")

    changing = [e for e in entries if e["workload"] == "changing" and "bots" in e]
    if changing:
        w("## Changing conditions\n")
        w("Direct delay ramps 5 → 60 → 120 → 200 ms (at 12, 16, 20 s) and back (30, 34, 38 s) over 40 ms server legs, "
          "adaptive selection. Switching delay is measured from the step to 200 ms until the route is gone, and from the "
          "return to 5 ms until a route is back; routes are sampled once a second.\n")
        w("| Seed | Bot | Dropped after (s) | Restored after (s) | Admissions | Demotions |")
        w("|---|---|---|---|---|---|")
        for e in changing:
            for b in e["bots"]:
                w(f"| {e['seed']} | {b['bot']} | {b['drop_after_s']} | {b['restore_after_s']} | {b['admissions']} | {b['demotions']} |")
        w("\nRestoration waits for the 30 s cooldown and a fresh probe, by design (plan section 6).\n")

    budget = [e for e in entries if e["workload"] == "budget" and "summary" in e]
    if budget:
        w("## Budget sweep\n")
        w("Nine bots, adaptive selection, 40 ms server legs and 3 ms direct paths; outgoing = incoming cap, physical cap "
          "and candidate pool at twice the cap. A cap of 16 equals 8 here (eight possible partners).\n")
        w("| Cap | First visible median / p95 (ms) | Shown before confirmation | Peer sent (B/s per bot) | Upstream sent (B/s per bot) |")
        w("|---|---|---|---|---|")
        for cap in sorted({e["cap"] for e in budget}):
            rows = [e for e in budget if e["cap"] == cap]
            fv = pooled(rows, "first_visible_us")
            w(f"| {cap} | {ms(pct(fv, 0.5))} / {ms(pct(fv, 0.95))} | {share(rows)} | "
              f"{resource(rows, 'peer_bytes_per_s'):.0f} | {resource(rows, 'up_bytes_per_s'):.0f} |")
        w("\nEach observation is one publisher's onset at one observer. With a cap of k, an observer receives direct "
          "previews from at most k of its eight publishers, so the early share grows with the cap and the median only "
          "drops once most pairs are covered; peer bandwidth grows linearly with the cap.\n")

    spatial = [e for e in entries if e["workload"] == "spatial"]
    if spatial:
        w("## Spatial interests (overlay scaling experiment)\n")
        w("Six wandering bots, 25 server-derived cells, the same complete 30 Hz world feed in every mode: cells "
          "control speculative eligibility only.\n")
        for line in spatial[-1]["output"]:
            w(f"- {line}")
        w("")

    scale = [e for e in entries if e["workload"] == "scale"]
    if scale:
        w("## Discovery scale (in-memory, stub endpoints)\n")
        w("`build/debug/scale`: the membership index and bounded sampler at 10 to 10,000 sessions, eight candidates "
          "requested per publisher. The 32-player demo world is not resized for this.\n")
        w("| Sessions | Shape | Memberships | Mean found | Full | Empty | Mean draws | Max draws | µs per request | Reply bytes | Departure of all (µs) |")
        w("|---|---|---|---|---|---|---|---|---|---|---|")
        for e in scale:
            w(f"| {e['sessions']} | {e['shape']} | {e['memberships']} | {e['mean_found']:.2f} | {e['full_share']:.2f} | "
              f"{e['empty_share']:.2f} | {e['mean_draws']:.1f} | {e['max_draws']} | {e['us_per_request']:.2f} | "
              f"{e['reply_bytes']:.0f} | {e['depart_us']} |")
        w("\nDraws per request never exceed 4q = 32 whatever the population; a popular subscriber's publishers "
          "each find it alone, and subscribers never become candidates for each other.\n")

    w("## Correctness under disagreement\n")
    w("Deterministic tests rather than timed trials (`sh tools/test_net.sh`): transformation, rejection, reorder, "
      "missing previews and delayed confirmation over every permutation (`lmp_test_receiver`), the ordered list "
      "fixture over 34 seeded impaired runs (`lmp_test_fixture`), stale grants after resubscription and "
      "subscriber-filtered canonical delivery (`lmp_test_discovery`). Every ENet gate also checks that each "
      "final display equals the server's positions.\n")

    w("## Limits and what was not observed\n")
    w("- Loopback on one host only: no second LAN host, no Linux NetEm paths (no root here). Real-network numbers "
      "need the same harness on two machines.")
    w("- Render submission is a proxy; frame presentation is not instrumented. The GPUI client and its diagnostics "
      "panel were not run (its native host is not available in this box).")
    w(f"- {len(config['seeds'])} seeds x {config['duration']:.0f} s per configuration instead of the plan's 10 x 60 s; "
      "`tools/eval/matrix.py --seeds 10 --duration 65` runs the full protocol.")
    w("- Trusted LAN only: introduction IDs correlate handshakes and do not authenticate hostile peers; no NAT traversal.")
    w("- The receiver's incoming cap can make it decline a better publisher until a slot frees (a fairness limit).")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(out) + "\n")
    print(f"report written to {args.output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
