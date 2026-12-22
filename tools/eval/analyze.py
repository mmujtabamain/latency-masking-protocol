#!/usr/bin/env python3
"""Compute LMP latency metrics from the JSON-lines traces of one trial.

A trial directory holds server.jsonl and bot-<n>.jsonl files written on one machine's monotonic
clock. Every onset a publisher generates is matched with the first visible start of motion of that
publisher at every observer, and with the first authoritative snapshot that shows the motion.
"""

import argparse
import json
import statistics
from pathlib import Path


def load(path):
    events = []
    with open(path) as handle:
        for line in handle:
            line = line.strip()
            if line:
                events.append(json.loads(line))
    return events


def percentile(values, fraction):
    if not values:
        return None
    ordered = sorted(values)
    index = min(len(ordered) - 1, max(0, round(fraction * (len(ordered) - 1))))
    return ordered[index]


def summary(values):
    values = [v for v in values if v is not None]
    if not values:
        return {"count": 0, "median_ms": None, "p95_ms": None}
    return {
        "count": len(values),
        "median_ms": round(statistics.median(values) / 1000, 2),
        "p95_ms": round(percentile(values, 0.95) / 1000, 2),
    }


class Bot:
    def __init__(self, name, events):
        self.name = name
        self.events = events
        self.id = next((e["id"] for e in events if e["ev"] == "join"), None)
        start = next((e for e in events if e["ev"] == "start"), {})
        self.mode = start.get("mode")
        self.seed = start.get("seed")
        self.onsets = [(e["t"], e["seq"], e["dir"]) for e in events if e["ev"] == "gen"]
        self.end = next((e for e in events if e["ev"] == "end"), None)
        self.last_t = events[-1]["t"] if events else 0
        self.first_t = next((e["t"] for e in events if e["ev"] == "join"), 0)


def first_in(events, low, high, predicate):
    for event in events:
        if low <= event["t"] < high and predicate(event):
            return event
    return None


def resources(bots):
    """Per-bot averages of correction and transport counters from each bot's end record."""
    ends = [b.end for b in bots if b.end]
    if not ends:
        return {}
    seconds = [max((b.last_t - b.first_t) / 1e6, 1e-3) for b in bots if b.end]

    def mean(key, per_second=False):
        values = [e.get(key, 0) / (s if per_second else 1) for e, s in zip(ends, seconds)]
        return round(sum(values) / len(values), 2)

    return {
        "corrections": mean("corrections"),
        "correction_distance": mean("correction_distance"),
        "snaps": mean("snaps"),
        "fallbacks": mean("fallbacks"),
        "unauthorized": mean("unauthorized"),
        "stale_previews": mean("stale_previews"),
        "up_bytes_per_s": mean("up_sent", True),
        "up_received_per_s": mean("up_received", True),
        "peer_bytes_per_s": mean("peer_sent", True),
        "peer_received_per_s": mean("peer_received", True),
        "previews_sent": mean("previews_sent"),
    }


def impairment(bots, server):
    """What the impairment stage did, summed over the bots' end records and the server's last
    counters. `overflow` counts datagrams the stage discarded on its own (queue full or datagram
    too large): that is not configured loss, so a trial with overflow > 0 is not valid."""
    totals = {"dropped": 0, "delayed": 0, "overflow": 0, "recorded": False}
    for bot in bots:
        if bot.end and "impair_overflow" in bot.end:
            totals["recorded"] = True
            for key in ("dropped", "delayed", "overflow"):
                totals[key] += bot.end[f"impair_{key}"]
    last = next((e for e in reversed(server) if e["ev"] == "impair_stats"), None)
    if last:
        totals["recorded"] = True
        for key in ("dropped", "delayed", "overflow"):
            totals[key] += last[key]
    return totals


def analyze(directory, settle_us=1_000_000, warmup_us=0, window=None):
    """Matches motion onsets with their first display at every other bot.

    warmup_us: ignore onsets within this long of either bot joining (startup is reported apart).
    window: optional (from_us, to_us) relative to the first join; only onsets inside it count.
    """
    directory = Path(directory)
    bots = [Bot(path.stem, load(path)) for path in sorted(directory.glob("bot-*.jsonl"))]
    origin = min((b.first_t for b in bots if b.first_t), default=0)
    server_path = directory / "server.jsonl"
    server = load(server_path) if server_path.exists() else []
    applies = [e for e in server if e["ev"] == "apply"]

    first_visible, confirmation, server_apply, arrival = [], [], [], []
    missing, matched, early = 0, 0, 0
    for publisher in bots:
        onsets = publisher.onsets
        for index, (t_gen, seq, _) in enumerate(onsets):
            t_next = onsets[index + 1][0] if index + 1 < len(onsets) else float("inf")
            if t_gen < publisher.first_t + warmup_us:
                continue
            if window and not (window[0] <= t_gen - origin < window[1]):
                continue
            apply = first_in(applies, t_gen, t_next, lambda e: e["id"] == publisher.id and e["seq"] >= seq)
            if apply:
                server_apply.append(apply["t"] - t_gen)
            for observer in bots:
                if observer is publisher:
                    continue
                # Ignore onsets the observer could not have seen: before it joined or too close to its end.
                if t_gen < observer.first_t + warmup_us or t_gen > observer.last_t - settle_us:
                    continue
                vis = first_in(observer.events, t_gen, t_next,
                               lambda e: e["ev"] == "vis" and e["id"] == publisher.id)
                snap = first_in(observer.events, t_gen, t_next,
                                lambda e: e["ev"] == "snap" and any(m[0] == publisher.id for m in e["moved"]))
                if vis is None:
                    missing += 1
                else:
                    matched += 1
                    first_visible.append(vis["t"] - t_gen)
                    if snap is not None and vis["t"] < snap["t"]:
                        early += 1
                if snap is not None:
                    confirmation.append(snap["t"] - t_gen)
                # Arrival-level timing: the first preview (direct or relayed) carrying the onset.
                pv = first_in(observer.events, t_gen, t_next,
                              lambda e: e["ev"] == "pv" and e["id"] == publisher.id and e["seq"] >= seq)
                if pv is not None:
                    arrival.append(pv["t"] - t_gen)

    return {
        "trial": directory.name,
        "modes": sorted({b.mode for b in bots if b.mode}),
        "bots": [{"name": b.name, "id": b.id, "seed": b.seed, "onsets": len(b.onsets)} for b in bots],
        "matched": matched,
        "missing": missing,
        "visible_before_confirmation": early,
        "first_visible": summary(first_visible),
        "confirmation": summary(confirmation),
        "server_apply": summary(server_apply),
        "arrival": summary(arrival),
        "resources": resources(bots),
        "impairment": impairment(bots, server),
        "raw": {"first_visible_us": first_visible, "confirmation_us": confirmation, "arrival_us": arrival},
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("trial", type=Path)
    parser.add_argument("--raw", action="store_true", help="include raw samples")
    args = parser.parse_args()
    result = analyze(args.trial)
    if not args.raw:
        result.pop("raw")
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    main()
