# Latency Masking Protocol (LMP)

LMP lets clients show each other's elements early over direct peer links (or a server relay)
when that path is faster than the trip through the server, while the server stays the only
authority. The wire contract is [spec/lmp.md](spec/lmp.md) (wire version 4); the original design
record and its reasoning are in [plan/plan.lmp.md](plan/plan.lmp.md), and the measured results
are in [eval/report.md](eval/report.md). This page is the working guide: what the code does, how
the preview/verdict/coverage model is split between core and consumers, and how the two example
consumers and the evaluation harness use it.

The repository root holds the LMP core and its flat C ABI (`protocol/src`, `protocol/ffi`,
`docs/spec`). Two example consumers live under `examples/`: `examples/netplay`, a standalone
ENet movement demo and evaluation harness with its own README, project and run scripts, and
`examples/mc-mod`, the Fabric Minecraft integration with its own README. The shared bindings
and tools under `common/` and `tools/` support them in this combined tree.

## In one paragraph

A publisher sends every element upstream first — either as an LMP `SUBMIT` on the reliable
events channel, or over the application's own ordered upstream channel when it settles through
coverage — and, when it holds directed grants, also sends a `PREVIEW` straight to each granted
subscriber over a peer link. The server consumer verifies each submitted element against what
the server actually did and answers with a `VERDICT`: an accepted verdict carries the 32-byte
SHA-256 digest of the exact submitted element, while an empty or mismatching digest is a
rejection. The server also emits a monotonic `COVERAGE` watermark saying that authoritative
state includes every sequence through it from that publisher on that stream. The core
validates identities, authorization, link and generation bindings, element sizes, sequences,
coverage and the bounded late/duplicate window, and relays status and records; it never stores
preview elements, deadlines, settlement or rollback state. Each consumer keeps its own
provisional state and reconciliation: Minecraft overlays and packet reconciler, the netplay
example's preview store and contiguous replay. The server introduces a few relevant candidates
instead of a full directory, admits routes within caps at both ends and can revoke them at any
time. Publishers keep routes that measurably arrive early and replace the rest. With every peer
link gone the game still runs through the server alone.

## Code map

| Path | What it holds |
| --- | --- |
| `protocol/src/types.c3` | Wire version constants, element stream ids/sizes, channels and delivery, `Config` defaults |
| `protocol/src/codec.c3` | Generic envelope (type, flags, length) and the table-driven record schemas and channels |
| `protocol/src/elements.c3` | `ElementRx` receiver: per-publisher coverage watermark, 256-sequence arrival/duplicate window, `PREVIEW`/`COVERAGE`/`DISCARD` events, diagnostics |
| `protocol/src/digest.c3` | SHA-256 digest of element bytes used by `VERDICT` |
| `protocol/src/membership.c3` | Dense per-group publisher and subscriber arrays with swap-delete and generations |
| `protocol/src/outbox.c3` | Bounded encoded-message queue drained by the transport adapter |
| `protocol/src/server.c3` | `ServerCore`: sessions, element streams, submission validation and digest ledger, verdict/coverage/relay, grants, leases, transfers, timing, shared introductions |
| `protocol/src/client.c3` | `ClientCore`: subscriptions, `publish`/`preview_element`, preview authorization, relay intake, grants, leases, consumer events |
| `protocol/src/link.c3` | Shared client peer-link mechanics: dial/hangup, Peer hello, probes, RTT, profile hooks |
| `protocol/src/direct.c3` | Direct-preview core profile: direct hello/mode, interest, introductions and probe measurement, direct grants, relay, pause |
| `protocol/src/full/discovery.c3` | `lmp_full` server policy: bounded sampling, paired introductions, directional admission (`ADMIT_ASK`/`OFFER`/`REPLY`), caps |
| `protocol/src/full/peers.c3` | `lmp_full` client policy: candidates, cooldowns, discovery timers, admission requests, probe handling, route `REPORT`s |
| `protocol/src/full/selection.c3` | `lmp_full` adaptive selection: saving estimates, utility, hysteresis, replacement and demotion |
| `protocol/src/sim.c3` | Seeded in-memory network used by deterministic tests and the scale harness |
| `protocol/test/` | Codec, receiver, server, direct-profile, fixture and full-discovery/scale tests |
| `protocol/ffi/` | Flat C ABI v3 (`lmp_abi.h`), C3 wrapper, JNI shim, native build script and Java smoke test; core direct-preview profile only (`lmp_full` is not linked) |
| `tools/spec/vectors.c3` | Generates the codec conformance vectors from the C3 reference codec |
| `tools/test_protocol.sh` | Compiles and runs the core and full-profile tests without ENet or GPUI |
| `docs/spec/lmp.md`, `docs/spec/vectors.json` | Normative wire specification version 4 and its conformance vectors |
| `examples/netplay/` | Standalone ENet movement example: `Session` adapter, `ClientCore`/`lmp_full`, `PreviewStore`, `RemoteView`, server, bot, shared wire/motion; README for build/run |
| `examples/mc-mod/` | Fabric Minecraft consumer: stream element bindings, `ServerPreviewValidator`, `PreviewPolicy`/`PacketReconciler`, peer transport; README for wiring/settings |
| `common/bindings/enet/` | ENet bridge used by the netplay example (delivery classes, peer host, RTT, impairment) |

The core never touches sockets or clocks: adapters feed it bytes and microsecond timestamps and
drain its outbox. That is what lets the same code run in deterministic tests, the headless bot,
the GUI client, the server and the native FFI library. The wire format is specified in
[spec/lmp.md](spec/lmp.md); the ABI header is `protocol/ffi/lmp_abi.h` and the Minecraft wiring
is documented in `examples/mc-mod/README.md`.

## Element previews, verdicts and coverage

Wire version 4 has one preview model for all streams instead of per-stream delivery policies.
The core validates and routes; each consumer owns provisional state and reconciliation.

| Stage | Record / event | Core does | Consumer does |
| --- | --- | --- | --- |
| Publish | `SUBMIT` upstream on channel 4 (or the application's own ordered upstream channel) | Validates stream, publication group/generation, element size and sequence; stores the SHA-256 digest in a 16-entry ledger; notifies the server consumer; auto-relays if enabled | Encodes the element from the action/state and hands it to the core (Minecraft `core.publish`; netplay `preview_element`) |
| Verify | server submission notification | Shows the validated `(publisher session, stream, sequence, element)` to the server consumer | Checks the submitted element read-only against what the server actually did; answers accepted with the element's SHA-256 digest, or rejected with empty |
| Settle one | `VERDICT` on channel 4 to publisher and subscribers → client `VERDICT` event | Verifies accepted digest equals SHA-256 of the submitted element; empty/mismatch relays as rejection; client validates payload shape | Compares accepted digest with its pending element (confirm) or restores owned fields on rejection |
| Preview | direct `PREVIEW` (grant, session, stream, sequence, element) on channel 2 over a peer link, or server `RELAY` → client `PREVIEW` event | Authorizes grant/link/group/generation and flags, validates element, drops late (≤ coverage) and out-of-window/duplicate sequences | Applies or replays the element provisionally; owns TTL and duplicate handling beyond the core window |
| Settle range | `COVERAGE` on channel 3 to subscribers → client `COVERAGE` event | Keeps one monotonic watermark per publisher and stream; refuses lower/equal values; clears crossed arrival slots | Treats every entry at or below the watermark as covered: drops or hides provisional state and adopts authoritative state |
| Drop provisional | local `DISCARD` event | Emitted when an incoming route is revoked/forgotten, a peer link is lost, a publisher leaves or a matching subscription is removed; coverage watermark stays | Drops provisional entries for that publisher/stream and restores authoritative values |
| Route change | `GRANT` / `REVOKE` (and `GRANT_TRANSFER`) on channel 3 → `GRANT`/`REVOKE` events | Issues, renews, transfers and revokes leases; remembers revoked ids for 2 s to classify stale in-flight previews | Updates route diagnostics and falls back when routes disappear; never treats route state as confirmation |

The core's receiver keeps only the coverage watermark, a bounded arrival-timestamp ring and
diagnostic counters; expiry is always the consumer's. The two consumers exercise different
halves of the model:

| Consumer | Provisional model | Settled by | Expiry / rollback |
| --- | --- | --- | --- |
| **Minecraft** (`examples/mc-mod`) | `PreviewPolicy` + `PacketReconciler`: pending `(publisher player, stream, sequence)` entries apply stream 1 movement pose, stream 3 literal block state and stream 4 living flags/hands or discrete actions (0x80–0x84) provisionally. Vanilla updates maintain the latest confirmed values; teleports supersede pending hints | Accepted `VERDICT` digest matching the pending element confirms without a second write; rejection/mismatch resolves it; `COVERAGE` and `DISCARD` (including from route revocation/loss) filter or drop entries. `ServerPreviewValidator` checks actual vanilla outcomes for submitted elements; `LmpServerSession` polls submissions, answers SHA-256 digest verdicts and emits per-stream coverage at tick end | Local 8-second preview TTL restores only the fields still owned by that entry; `lmp=false` / mode change clears all state |
| **Netplay example** (`examples/netplay`) | Movement is element stream 1 with a fixed 1-byte element (a direction code per input sequence) on the example's own input channel. The client calls `ClientCore.preview_element` per sampled input; `PreviewStore` keeps unique pending direction codes above coverage and `RemoteView` replays the contiguous run on top of the latest snapshot base. The server relays input elements explicitly in relay mode and calls core `coverage` after applying inputs; snapshots carry per-player checkpoint coverage. No verdicts are used on the movement stream | `COVERAGE` from snapshots (checkpoint coverage) and core `COVERAGE` events; route loss/`DISCARD` drops pending codes | 4.5-second TTL in `PreviewStore`; authoritative snapshot base plus smoothed corrections replace predictions |

The server only verifies and relays; it never simulates gameplay or computes previewed state for
the application. Minecraft's server consumer implements adaptive saving-based direct-preview
admission (with mesh/random modes for tests) over the core's direct-preview profile; the
netplay example uses the full profile (`lmp_full`) for discovery and selection and explicit
coverage settlement.

## Modes

The modes belong to the netplay example (`examples/netplay`); see its README for how to build
and run the example, its presets, server window, trials and evaluation. Choose with
`client --mode …` or `bot --mode …`; all modes use the same server. The GUI client and the run
presets default to `adaptive` (LMP on); `--no-lmp` and `run.sh --<preset> no-lmp` turn it off.
The bot keeps `server` as its default so trials always name their mode.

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
- The server tells both sides of a pair each other's endpoint; the lower session ID dials. A
  link carries nothing until a Peer hello bound to that introduction arrives. Unknown
  connections are dropped after 3 s.
- Three probes 100 ms apart give the direct RTT. Adaptive mode compares
  `direct = RTT(i,j)/2` with `indirect = upstream queue + RTT(i,S)/2 + server wait + RTT(S,j)/2`,
  enters above 10 ms of saving, retains above 5 ms and demotes after two low evaluations.
  Receivers report every 2 s how many elements were settled (covered) and how many were
  previewed early, with their mean lead (`REPORT`); the core's element receiver computes the
  lead diagnostics from preview arrival to coverage.
- Defaults: 4 outgoing and 4 incoming routes, 8 physical links, 8 candidates, 2 probes at a time,
  30 s leases renewed every 10 s, 30 s cooldown doubling to 5 minutes.
- The client's **Show peer diagnostics** checkbox shows routes, RTTs, matched lead, pending
  previews, corrections, expiries and fallbacks. Pending and correction counts come from the
  consumer's store; core diagnostics expose routes, RTT, lead samples and counters. Unknown
  measurements read "unknown".
- The client's bottom bar has **Random motion** (the player walks itself around the world,
  turning away from walls; held keys still steer; `client --random-motion` turns it on at
  launch) and **Debug**, which unfolds sending and receiving delays, server positions, update
  paths and peer diagnostics. With **Show update paths** on (the default), each remote player
  carries a small dot: green **direct** (a preview arrived on a direct route in the last
  250 ms), blue **relay** (previews arrive, but not on a direct route) or grey **server**
  (snapshots and interpolation only).

## The server window

This section describes the netplay example's server window; it is not part of the LMP core.
`./run.sh server` in `examples/netplay` opens a window with a slim header (players, peer links,
spatial when on), the World and Network tabs and a **Details** toggle for the side panel.
One-way routes use chevrons (›››) pointing toward the recipient. Two-way routes share a single
row of bars (|||). When the two publishers belong to different groups, the lower player ID
determines the group colour (native GPUI paths: `gpui::drawing()` and `gpui::path()` in
`common/bindings/gpui/components/drawing.c3`).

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
ENet thread captures every 100 ms (`examples/netplay/src/shared/netview.c3`); the server never
sees peer RTTs or preview traffic, so the window shows only what it knows.

Trusted LAN or one machine only: introductions correlate handshakes, they do not authenticate
hostile peers, and there is no NAT traversal or relaying through peers.

## Running trials

These commands belong to the netplay example (`examples/netplay`; paths are relative to the
example tree, which is this repository root in the combined checkout). Its README covers the
build/run scripts and presets.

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

The netplay example's gates check the protocol over real ENet links:

| Gate | Checks |
| --- | --- |
| `tools/eval/check_baseline.py` | Three headless clients reproduce a deterministic server-only trace (same onset scripts, all displays match the server) |
| `tools/eval/check_m2.py` | Server-only and server-relayed modes end to end over ENet; final displays match the server and relay shows motion before confirmation |
| `tools/eval/check_m3.py` | Discovery forms bounded, consistent routes over ENet in mesh and random modes |
| `tools/eval/check_m4.py` | Fast path 80/90/3 ms: direct previews far ahead of the relay baseline; mid-run direct loss falls back to server interpolation |
| `tools/eval/check_m5.py` | Adaptive selection avoids a slow peer and recovers from broken and changing paths |
| `tools/eval/check_m6.py` | Spatial interests: no irrelevant or unauthorized preview, routes survive crossings by grant transfer |
| `tools/eval/check_m7.py` | The evaluation reproduces and its report discloses its limits |

The deterministic protocol tests (`sh tools/test_protocol.sh` at the repository root) compile
core and `lmp_full` without ENet or GPUI: codec round-trips and rejections, the element receiver
window/coverage/discard rules, client and server validation of submissions, verdicts, relay and
coverage, the direct-preview profile, the fixture workload and full discovery/scale. The ABI
smoke test and native staging steps are in `examples/mc-mod/README.md`.

## Evaluation

The evaluation harness belongs to the netplay example; in its tree the tools live under
`tools/eval/` (see `examples/netplay/README.md` for how it is run). The report is in
`docs/eval/report.md`.

```sh
python3 tools/eval/matrix.py build/debug build/eval --seeds 2 --duration 20
python3 tools/eval/report.py build/eval docs/eval/report.md
```

`--seeds 10 --duration 65` runs the plan's full protocol. `--only fast_path budget scale` runs a
subset. Raw traces stay under `build/eval/trials/`.
