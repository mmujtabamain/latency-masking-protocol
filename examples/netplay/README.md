# Netplay example

A standalone ENet + GPUI client/server world built on the LMP core in
[`../../protocol/src`](../../protocol/src). The server owns one box per connected client in a
1000 × 1000 world. The client camera follows its own box as it moves with WASD or the arrow
keys. Remote movement is previewed through the LMP movement element stream, settled by
coverage, and rendered by the consumer-owned preview store.

This example owns its own `project.json`, build directory, runner, presets, tests and tools.
The repository root is the LMP protocol core only; nothing here is built or run by the root
`project.json` or root `run.sh`.

## Layout

| Path | Contents |
| --- | --- |
| `project.json` | Standalone C3 project building `server`, `client`, `bot` and `scale` from this directory, including `../../protocol/src/**`, `../../common/bindings/**` and vendored ENet C sources |
| `setup.sh`, `run.sh` | Example setup (toolchain check, dependencies, build and staging) and launcher |
| `scripts/` | `run_preset.py` multi-window preset launcher, shared `development.sh` helpers, house-style `setup.sh` logic, and `tests/` Python tests for presets |
| `src/server/` | Authoritative ENet server, world simulation, commands and GPUI server window |
| `src/client/` | GPUI client form and world view |
| `src/bot/` | Headless scripted client writing JSON-lines traces for evaluation |
| `src/shared/` | Wire encoding, movement, delay/impairment, traces and window view helpers |
| `src/game/` | Session adapter, prediction, remote rendering, preview store and movement session |
| `test/` | C3 unit tests for shared/client/server code |
| `tools/` | `test_net.sh`, release smoke tools, benchmark, `eval/` milestone gates and matrix, `demo/` capture scripts, and `winshot/` capture helpers |
| `build/`, `.tmp/` | Local build output and preset/evaluation scratch (ignored) |

The in-memory discovery scale harness lives at `../../tools/scale/main.c3` in the core
repository. The example project exposes it as its `scale` target (built to this example's
`build/`), and `tools/test_net.sh` builds it alongside `server`, `bot` and `client`.

## Setup and build

From this directory:

```sh
./setup.sh              # ensure common/c3 toolchain + dependencies, build server & client (debug)
./setup.sh release      # optimized build
./setup.sh --clean      # discard common/c3, build and downloaded toolchain archives first
```

`setup.sh` uses the repository-local toolchain in `../../common/c3/` (the root
`../../setup.sh` installs it if needed), fetches dependencies for this project, builds
`server` and `client`, copies shared assets beside the executables and stages the GPUI
native host library when `common/native/prebuilt/<platform>/` exists. Build the GPUI host
once with `../../common/native/build_host.sh` if you want the GUI windows.

Manual commands from this directory:

```sh
../../common/c3/c3c build server -O0 -g -q --build-dir build/debug/obj/server --output-dir build/debug
../../common/c3/c3c build client -O0 -g -q --build-dir build/debug/obj/client --output-dir build/debug
../../common/c3/c3c build bot -O0 -g -q --build-dir build/debug/obj/bot --output-dir build/debug
../../common/c3/c3c build scale -O0 -g -q --build-dir build/debug/obj/scale --output-dir build/debug
../../common/c3/c3c test --build-dir build/debug/test-obj --output-dir build/debug
```

All outputs go to this example's `build/` directory.

## Runnable executables

Published release archives include this example's server, client and GPUI runtime. Download
the archive for your platform from the [v0.1.0 release](https://github.com/mmujtabamain/latency-masking-protocol/releases/tag/v0.1.0).
GitHub Actions builds archives for Linux x86-64 (Ubuntu 24.04), macOS on Apple Silicon, and
Windows x86-64. Open two terminals in the extracted folder and start the server in one and
the client in the other.

```sh
./server --headless
./client
```

On Windows, use `./server.exe --headless` and `./client.exe` in PowerShell. Omit
`--headless` to open the server window.

## Targets

- `server` — authoritative ENet server. Opens a GPUI window by default and shows the shared
  world. Pass `--headless` to run without a window.
- `client` — GPUI connect form and world view. `--mode server|relay|mesh|random|adaptive`
  chooses how remote movement is previewed (see [docs/lmp.md](../../docs/lmp.md)).
- `bot` — headless scripted client for trials: same network path as the client, seeded
  movement scripts, JSON-lines traces.
- `scale` — in-memory discovery scale harness (10 to 10,000 sessions), built from
  `../../tools/scale/main.c3`.

The Latency Masking Protocol (LMP) core lives in `../../protocol/src/`: a sans-I/O core
shared by the server, client and bot. [docs/lmp.md](../../docs/lmp.md) explains the
protocol, modes, trial tools and milestone gates; [docs/eval/report.md](../../docs/eval/report.md)
is the evaluation report. The root [README](../../README.md) covers the core repository.

## GPUI bindings

The `gpui` module under `../../common/bindings/gpui/` provides a fluent C3 API over the
vendored GPUI.NET native host. Applications construct native elements in C3; the host
performs layout, text shaping, painting and window management. Build the native host once
with `../../common/native/build_host.sh`, then run either target with `./run.sh`.

- [docs/architecture.md](../../docs/architecture.md)
- [docs/abi.md](../../docs/abi.md)
- [docs/packaging.md](../../docs/packaging.md)
- [docs/performance.md](../../docs/performance.md)

## Build and run

```sh
./setup.sh
./run.sh server          # GUI server on 127.0.0.1:8080
./run.sh server -- --headless
./run.sh client          # client with a connect form
```

Run the client with an optional prefilled address:

```sh
./run.sh client -- 127.0.0.1 8080
./run.sh client -- 127.0.0.1 8080 --connect   # skip the form
```

Pass `release` as the preset for an optimized build:

```sh
./run.sh server release -- --headless
./run.sh client release
```

### Per-client LMP

Choose **Movement mode** on the connection form or open **Debug** in any client, including
a preset window. Changing mode rejoins only that client with a new player ID and spawn
position. Selecting the current mode leaves it connected.

| Mode | How this client receives remote movement |
| --- | --- |
| Server (LMP off) | Authoritative snapshots only |
| Relay | The server forwards eligible inputs as they arrive, then confirms movement in snapshots |
| Adaptive (default) | Direct peer previews when faster, otherwise server snapshots |

Use `--mode server`, `--mode relay`, or `--mode adaptive` to choose the initial mode.
`--no-lmp` means Server. Clients launched in Mesh or Random also retain that option.

### Run presets

Run presets start a local server and several automatically connected clients in a tiled
desktop layout. Client grids are written as columns × rows. Without a `server-` prefix the
server is headless; with it, the server window occupies the full-height first column.

| Command | Server window | Layout |
| --- | --- | --- |
| `./run.sh --2x1` | headless | 2 clients side by side |
| `./run.sh --2x2` | headless | 4 clients in a 2 × 2 grid |
| `./run.sh --3x2` | headless | 6 clients in a 3 × 2 grid |
| `./run.sh --server-1x2` | left column | 2 clients stacked on the right |
| `./run.sh --server-2x2` | left column | 4 clients in a 2 × 2 grid on the right |

Add `--spatial` to any preset to assign interest cells automatically as players move. For
example, run `./run.sh --server-2x2 --spatial` and open **Network → Interests** to see the
5 × 5 cell grid. Presets use one global group by default.

Add `release` after a preset name for an optimized build, and use `./run.sh --list` to print
the available presets. LMP is on by default: preset clients run in `adaptive` mode. Name
another mode after the preset (`./run.sh --server-1x2 relay`, `mesh` or `random`;
`release relay` works too), or `no-lmp` to run them server-only, where remote players move
only when the server's snapshots do and a large processing delay shows in full. A single
client takes `--mode <mode>` or `--no-lmp` the same way. The launcher fits the grid to the
usable area of the active desktop (excluding the macOS menu bar and Dock, the Windows
taskbar, or the X11 work area) and stops the server when all client windows close or on
Ctrl-C. Logs and a `state.json` placement report are written to `.tmp/presets/<preset>/`
under this example directory.

Clients start one at a time and the launcher waits for each to join before opening the next,
so window focus ends on the last client (the bottom-right slot). On Windows and X11 the
launcher also enforces the final outer frame rectangle and activates that last window
directly; on X11 it sends the EWMH move/resize and active-window requests and corrects for
the window manager's decoration handling. `python3 scripts/tests/test_run_presets.py`
checks every preset's window count, placement, focus, join logs and shutdown cleanup.
`python3 scripts/tests/test_preset_modes.py` checks the mode selection logic.

On Wayland desktops that also provide XWayland, presets use X11 so window placement can be
enforced. Pure Wayland does not allow applications to position top-level windows; clients
still launch, but the compositor chooses their positions.

## Tests

```sh
sh tools/test_net.sh          # build server, bot, client, scale; unit tests; ENet release probe
sh tools/test_net.sh --gates  # plus every milestone gate (several minutes)
```

`tools/test_net.sh` builds from this example's `project.json` into `build/debug`, runs the
unit-test filters (`test_shared_wire`, `test_shared_motion`, `test_shared_impair`,
`test_commands`, `test_client_prediction`, `test_client_diagnostics`, `lmp_test`), runs the
ENet headless release smoke, and optionally every gate under `tools/eval/`.

## Server options

```text
server [--headless] [--bind <address>] [--port <port>] [--window <x> <y> <w> <h>]
       [--processing-delay <ms>] [--trace <file>] [--spatial]
       [--impair server[:<port>][@<start ms>]=<delay ms>[/<jitter ms>[/<loss %>]]]...
```

`--spatial` derives movement interests from 200 × 200 cells; `--impair` injects seeded
delay, jitter and loss beneath ENet for trials; `--trace` writes a JSON-lines trace.

Defaults are `127.0.0.1:8080`. Use `--bind 0.0.0.0` to accept connections from other
machines. The server assigns each client an ID, spawn position and color. The port uses UDP.
A disconnect event frees the player slot, and ENet detects unreachable peers through its
timeout mechanism. Use matching client and server builds. Older HTTP releases are
incompatible with this protocol.

## Controls

- `W` / up, `S` / down, `A` / left, `D` / right move the client's own box.
- The local box stays centered with a white border as the grid scrolls.
- Edge markers show the direction and ID of players outside the view.
- Close the window to leave.

Movement starts and stops on the next 60 Hz input tick. The client immediately predicts its
own position and replays unacknowledged directions from each confirmed position. Remote
players interpolate on a timeline two snapshots behind the server. The server window draws
the current simulation directly.

On the client, **Show server positions** outlines the latest received coordinates. The gap
between an outline and its box shows how far prediction or remote interpolation differs from
the latest snapshot.

**Sending delay** and **Receiving delay** independently hold outgoing and incoming datagrams
on both server and direct peer connections. ENet measures these delays in its round trips.
**Processing delay** defers admission and movement on the server. Each control accepts 0 to
2000 ms. Large combined delays can trigger timeouts.

## ENet networking

ENet 1.3.18 is compiled into the executables from `../../common/vendor/enet/` using the C3
bindings in `../../common/bindings/enet/`. Building requires a C compiler. No separate ENet
installation or runtime library is required.

The server owns one player per connected peer, up to 32. It simulates at 60 Hz and sends
independent snapshots at 30 Hz. Client and server use the same movement function, with a
speed of 210 world units per second and normalized diagonals. The server allows one movement
step per player per tick.

| ENet channel | Delivery | Payload |
| --- | --- | --- |
| 0 | Unreliable, sequenced | Newest input sequence and up to six consecutive directions |
| 1 | Unreliable, sequenced | Server tick and absolute world with per-player coverage |
| 2 | Unreliable, unsequenced | LMP previews (direct or server-relayed) and RTT probes |
| 3 | Reliable, ordered | LMP control: membership, discovery, grants, timing, recovery |
| 4 | Reliable, ordered | LMP element submissions and canonical outcomes/verdicts |

Connect data identifies protocol version 4 (`0x4c4d5004`); peer-to-peer links use
`0x4c4d5084`. Inputs carry a 64-bit sequence followed by one byte per direction, oldest
first. The byte is `(dx + 1) * 3 + dy + 1` for components in −1, 0, 1. Clients repeat recent
unacknowledged commands. The server ignores duplicates, skips gaps beyond the history window
and identifies the player by peer. It never accepts client coordinates. If input runs out,
movement stops.

Snapshots contain a 32-bit recipient ID, a 64-bit server tick and one record per player:
32-bit ID, two 16-bit coordinates at 1/64 world unit precision and the 64-bit input sequence
the server has consumed through (its coverage). Integers use network byte order. Colors
derive from IDs. A 32-player snapshot is 524 bytes before transport headers. Losing a
snapshot does not affect decoding the next one. Channels 2 to 4 carry the LMP envelope
described in [docs/lmp.md](../../docs/lmp.md).

To verify a running server without opening a window, use `./client --probe 127.0.0.1 8080`.
The probe joins, sends two moves, checks the acknowledged position and disconnects.

## Running trials

```sh
sh tools/test_net.sh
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
| `tools/eval/check_m2.py` | Server-only and server-relayed modes end to end; snapshot coverage is consistent with acknowledgements |
| `tools/eval/check_m3.py` | Discovery forms bounded, consistent routes over ENet in mesh and random modes |
| `tools/eval/check_m4.py` | Fast path 80/90/3 ms: direct previews far ahead of the relay baseline; mid-run outage falls back |
| `tools/eval/check_m5.py` | Adaptive selection avoids a slow peer, recovers from broken and changing paths |
| `tools/eval/check_m6.py` | Spatial interests: no irrelevant or unauthorized preview, routes survive crossings |
| `tools/eval/check_m7.py` | The evaluation reproduces and its report discloses its limits |

The deterministic tests (`../../common/c3/c3c test --test-filter lmp_test` from this
directory) cover the core without a network: every element/verdict/coverage permutation,
discovery, adaptive selection, interests and sampling at 10,000 sessions.

## Evaluation

```sh
python3 tools/eval/matrix.py build/debug build/eval --seeds 2 --duration 20
python3 tools/eval/report.py build/eval ../../docs/eval/report.md
```

`--seeds 10 --duration 65` runs the plan's full protocol. `--only fast_path budget scale` runs
a subset. Raw traces stay under `build/eval/trials/`.

## Demo and capture tools

`tools/demo/` and `tools/winshot/` hold the Linux/X11 demo recording and window capture
helpers used by release verification. `tools/bench.sh` builds and runs the GPUI binding
benchmark in `tools/bench/`. Release smoke tools (`tools/smoke_release.py`,
`tools/run-release-smoke.sh`) are invoked by the GitHub Actions release workflows from the
repository root and launch the packaged binaries beside their bundled assets.
