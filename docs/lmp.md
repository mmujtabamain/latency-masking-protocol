# Latency Masking Protocol (LMP)

LMP lets clients show each other's actions early over direct peer links when a direct path is
faster than the trip through the server, while the server stays the only authority. The design
and its reasoning are in [plan/plan.lmp.md](plan/plan.lmp.md); the measured results are in
[eval/report.md](eval/report.md). This page is the working guide: what the code does, how to
run it and how each milestone is checked.

## In one paragraph

A publisher sends every operation upstream first and, when it has a directed grant to a
subscriber, also sends a preview straight to that subscriber. The subscriber shows the preview
as a guess and settles it when the server's decision or checkpoint arrives: confirmed, corrected
or removed. Each operation has an ID (session, stream, sequence), so a copy that arrives both
ways counts once. The server introduces a few relevant candidates instead of a full directory,
admits routes within caps at both ends and can revoke them at any time. Publishers keep the routes
that measurably arrive early and replace the rest. With every peer link gone the game still runs
through the server alone.

## Code map

| Path | What it holds |
| --- | --- |
| `protocol/src/types.c3` | IDs, policies, delivery classes, `Config` and its defaults |
| `protocol/src/codec.c3` | The generic envelope (type, flags, length) and the table-driven record schemas |
| `protocol/src/receiver.c3` | Ordered receivers for SPECULATIVE, AUTHORITATIVE and LATEST_STATE streams |
| `protocol/src/covered.c3` | The COVERED receiver: previews settled by checkpoint coverage (movement) |
| `protocol/src/membership.c3` | Dense per-group publisher and subscriber arrays with swap-delete and generations |
| `protocol/src/server.c3` | `ServerCore`: sessions, streams, decisions, baselines, grants, relay mode, timing, shared introductions |
| `protocol/src/client.c3` | `ClientCore`: subscriptions, publishing, preview authorization, covered/operations receivers |
| `protocol/src/link.c3` | Shared client peer-link mechanics: dial/hangup, Peer hello, probes, RTT |
| `protocol/src/direct.c3` | Direct-preview profile in core: stream-2 operations, interest/membership, direct grants, coverage, relay, pause |
| `protocol/src/full/discovery.c3` | `lmp_full` server policy: bounded sampling, paired introductions, directional admission |
| `protocol/src/full/peers.c3` | `lmp_full` client policy: candidates, cooldowns, links, Peer hello, probes |
| `protocol/src/full/selection.c3` | `lmp_full` adaptive selection: estimates, usefulness, hysteresis, replacement |
| `protocol/ffi/` | Core-only flat C ABI, JNI shim and host native build (`lmp_full` is not linked) |
| `protocol/src/sim.c3` | Seeded in-memory network used by the deterministic tests |
| `examples/netplay/src/game/session.c3` | The ENet adapter: upstream and peer hosts, upstream-first servicing, modes |
| `examples/netplay/src/game/remote.c3` | Remote rendering: replay of previewed inputs above coverage, smoothing, fallback |
| `common/bindings/enet/` | Bridge (delivery classes, peer host, RTT, traffic) and the impairment stage |

The core never touches sockets or clocks: adapters feed it bytes and microsecond timestamps and
drain its outbox. That is what lets the same code run in the deterministic tests, the headless
bot, the GUI client and the server.

The wire format is specified in [spec/lmp.md](spec/lmp.md). `examples/mc-mod` is the
direct-preview profile (spec 9.7): it calls the same C3 core through the JNI bridge in
`protocol/ffi/`, while Java supplies only Minecraft's direct-preview policy (entity-tracking
interest, introductions and grant rules). The full discovery policy lives in `lmp_full` and is
used by `examples/netplay`; the mod does not link it.

## Delivery policies

| Policy | Used by | Settled by |
| --- | --- | --- |
| COVERED | Movement inputs | A snapshot's per-player coverage: everything at or below it is settled |
| SPECULATIVE | The generic ordered list | The server's decision (accept, transform or reject), in server order |
| AUTHORITATIVE | Operations that must not be shown early | The decision only; never previewed |
| LATEST_STATE | Replaceable state | The newest canonical value |

## Modes

Choose with `client --mode …` or `bot --mode …`; all modes use the same server. The GUI client
and the run presets default to `adaptive` (LMP on); `client --no-lmp` and `run.sh --<preset> no-lmp`
turn it off. The bot keeps `server` as its default so trials always name their mode.

| Mode | Remote movement is shown from |
| --- | --- |
| `server` | Snapshots, interpolated two snapshots behind (the original behaviour) |
| `relay` | Input batches the server forwards on receipt, before simulation (baseline) |
| `mesh` | Direct previews to every reachable relevant peer (small runs only) |
| `random` | Direct previews to bounded random peers, same checks as adaptive, no scoring |
| `adaptive` | Direct previews to the peers that measurably arrive early (LMP) |

With `server --spatial` the server derives each player's interests from its confirmed position:
it publishes in its 200 × 200 cell and subscribes to the 3 × 3 cells around it. A cell change
transfers existing routes to the new group in one control message.

## Peer links in practice

- A client with a peer mode binds a second ENet host on an ephemeral port (`bot --peer-port`
  fixes it). Server traffic is always drained first, peer traffic up to a bound per iteration.
- The server tells both sides of a pair each other's endpoint; the lower session ID dials. A link
  carries nothing until a Peer hello bound to that introduction arrives. Unknown connections are
  dropped after 3 s.
- Three probes 100 ms apart give the direct RTT. Adaptive mode compares
  `direct = RTT(i,j)/2` with `indirect = upstream queue + RTT(i,S)/2 + server wait + RTT(S,j)/2`,
  enters above 10 ms of saving, retains above 5 ms and demotes after two low evaluations.
  Receivers report every 2 s how many settled operations arrived early and by how much.
- Defaults: 4 outgoing and 4 incoming routes, 8 physical links, 8 candidates, 2 probes at a time,
  30 s leases renewed every 10 s, 30 s cooldown doubling to 5 minutes.
- The client's **Show peer diagnostics** checkbox shows routes, RTTs, matched lead, pending
  previews, corrections, expiries and fallbacks. Unknown measurements read "unknown".
- The client's bottom bar has **Random motion** (the player walks itself around the world, turning
  away from walls; held keys still steer; `client --random-motion` turns it on at launch) and
  **Debug**, which unfolds sending and receiving delays, server positions, update paths and peer diagnostics.
  With **Show update paths** on (the default), each remote player carries a small dot: green
  **direct** (a preview arrived on a direct route in the last 250 ms), blue **relay** (previews
  arrive, but not on a direct route) or grey **server** (snapshots and interpolation only).

## The server window

`./run.sh server` opens a window with a slim header (players, peer links, spatial when on), the
World and Network tabs and a **Details** toggle for the side panel. One-way routes use chevrons (›››) pointing toward the recipient. Two-way routes share a single
row of bars (|||). When the two publishers belong to different groups, the lower player ID determines the group colour (native GPUI paths: `gpui::drawing()` and `gpui::path()` in `common/bindings/gpui/components/drawing.c3`).

- **World**: the map with the 5×5 interest cells, short movement trails, the routes and the
  players. Click a player to select it: its 3×3 interest neighbourhood is shaded and its routes
  stay bright while the rest dim.
- **Network**, with two topologies:
  - **Connections** (the default topology): every client on the server star plus the direct peer
    routes on top; an introduction with no grant yet is amber.
  - **Interests**: in spatial mode each cell group is a tile and the players sit in their
    publication cell; otherwise every player hangs off the global hub. A selected player's
    subscriptions are outlined.

The side panel shows the selected player (mode, server RTT, publication group, routes in and out),
input rate and route counts, the folded **Controls** (processing delay, a live delay and loss on
every datagram the server sends, the server relay, overlay toggles) and a short activity feed of
routes opened, moved between cells, closed, and introductions. The window draws from a copy the
ENet thread captures every 100 ms (`examples/netplay/src/shared/netview.c3`); the server never sees peer RTTs or
preview traffic, so the window shows only what it knows.

Trusted LAN or one machine only: introductions correlate handshakes, they do not authenticate
hostile peers, and there is no NAT traversal or relaying through peers.

## Running trials

```sh
sh tools/test_net.sh                    # build server, bot, client, scale; unit tests; release probe
sh tools/test_net.sh --gates            # plus every milestone gate (several minutes)
python3 tools/eval/run.py build/debug build/try --bots 3 --mode adaptive --duration 10
python3 tools/eval/analyze.py build/try # first-visible, confirmation, arrival, resources
```

`run.py` starts a headless server and the bots on this machine with traces in one folder.
Impairment is injected beneath ENet with `--impair` on the server (`server=…`) and the bots
(`upstream=…`, `peer=…`, `peer:<port>=…` for one destination, `@<ms>` to start later), for
example the fast path from the plan:

```sh
build/debug/server --headless --port 9000 --impair server=90 &
build/debug/bot --port 9000 --mode adaptive --impair upstream=80 --impair peer=3 --trace a.jsonl &
build/debug/bot --port 9000 --mode adaptive --impair upstream=80 --impair peer=3 --trace b.jsonl
```

`bot --render latest` draws remote boxes at the newest snapshot without interpolation, the
matched-rendering control.

## Milestone gates

| Gate | Checks |
| --- | --- |
| `tools/eval/check_baseline.py` | Three headless clients reproduce the server-only baseline |
| `tools/eval/check_m2.py` | Server-only and server-relayed modes end to end on wire v3; list convergence with a late joiner |
| `tools/eval/check_m3.py` | Discovery forms bounded, consistent routes over ENet in mesh and random modes |
| `tools/eval/check_m4.py` | Fast path 80/90/3 ms: direct previews far ahead of the relay baseline; mid-run outage falls back |
| `tools/eval/check_m5.py` | Adaptive selection avoids a slow peer, recovers from broken and changing paths |
| `tools/eval/check_m6.py` | Spatial interests: no irrelevant or unauthorized preview, routes survive crossings |
| `tools/eval/check_m7.py` | The evaluation reproduces and its report discloses its limits |

The deterministic tests (`common/c3/c3c test --test-filter lmp_test`) cover the core without a
network: every preview/decision permutation, the list fixture under impairment, discovery,
adaptive selection, interests, sampling at 10,000 sessions.

## Evaluation

```sh
python3 tools/eval/matrix.py build/debug build/eval --seeds 2 --duration 20
python3 tools/eval/report.py build/eval docs/eval/report.md
```

`--seeds 10 --duration 65` runs the plan's full protocol. `--only fast_path budget scale` runs a
subset. Raw traces stay under `build/eval/trials/`.
