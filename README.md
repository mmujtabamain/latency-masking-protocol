# Latency Masking Protocol

A small C3 client/server world built on the `gpui` bindings. The server owns
one box per connected client in a 1000 × 1000 world. The client camera follows
its own box as it moves with WASD or the arrow keys.

## Repository layout

| Directory | Contents |
| --- | --- |
| `protocol/src/` | Transport-independent LMP core, using only the C3 standard library |
| `protocol/test/` | Protocol tests and deterministic simulations |
| `examples/netplay/` | Client, server, bot, game rules, ENet adapter and demo tests |
| `examples/mc-mod/` | LMP Netplay: the same idea as a Minecraft 26.4 Fabric mod, with a pure-Java LMP ([README](examples/mc-mod/README.md)) |
| `docs/spec/` | The LMP wire specification and the codec's conformance vectors |
| `common/assets/` | Shared fonts and runtime assets |
| `common/bindings/` | C3 bindings for ENet and GPUI |
| `common/native/`, `common/vendor/` | Native host build scripts, patches and upstream dependencies |
| `common/c3/`, `common/lib/` | Local toolchain installed by setup and C3 libraries |
| `common/test/` | Binding and native host tests |
| `tools/` | Scale harness, benchmarks, evaluation, packaging and verification |

Run commands from the repository root. The root `project.json` builds all targets
and collects the three test suites. Run `./tools/test_protocol.sh` to test LMP
without building ENet, GPUI or the demo. Setup and run scripts copy shared assets
beside the executables in `build/<preset>/`.

## Runnable executables

Download the archive for your platform from the [v0.1.0 release](https://github.com/mmujtabamain/latency-masking-protocol/releases/tag/v0.1.0).
GitHub Actions builds archives for Linux x86-64 (Ubuntu 24.04), macOS on Apple
Silicon, and Windows x86-64. Each archive contains the server, client, and
their GPUI runtime. Open two terminals in the extracted folder and start the
server in one and the client in the other.

```sh
./server --headless
./client
```

On Windows, use `./server.exe --headless` and `./client.exe` in PowerShell.
Omit `--headless` to open the server window.

## Targets

- `server` — authoritative ENet server. Opens a GPUI window by default and
  shows the shared world. Pass `--headless` to run without a window.
- `client` — GPUI connect form and world view. `--mode server|relay|mesh|random|adaptive`
  chooses how remote movement is previewed (see [docs/lmp.md](docs/lmp.md)).
- `bot` — headless scripted client for trials: same network path as the client,
  seeded movement scripts, JSON-lines traces.
- `scale` — in-memory discovery scale harness (10 to 10,000 sessions).

The Latency Masking Protocol (LMP) itself lives in `protocol/src/`: a sans-I/O core
shared by the server, the client and the bot. [docs/lmp.md](docs/lmp.md) explains
the protocol, the modes, the trial tools and the milestone gates;
[docs/eval/report.md](docs/eval/report.md) is the evaluation report.

## GPUI bindings

The `gpui` module under `common/bindings/gpui/` provides a fluent C3 API over the
vendored GPUI.NET native host. Applications construct native elements in C3;
the host performs layout, text shaping, painting, and window management.

Build the native host once with `./common/native/build_host.sh`, then run either
target with `./run.sh`.

- [docs/architecture.md](docs/architecture.md)
- [docs/abi.md](docs/abi.md)
- [docs/packaging.md](docs/packaging.md)
- [docs/performance.md](docs/performance.md)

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

Choose **Movement mode** on the connection form or open **Debug** in any client,
including a preset window. Changing mode rejoins only that client with a new
player ID and spawn position. Selecting the current mode leaves it connected.

| Mode | How this client receives remote movement |
| --- | --- |
| Server (LMP off) | Authoritative snapshots only |
| Relay | The server forwards eligible inputs as they arrive, then confirms movement in snapshots |
| Adaptive (default) | Direct peer previews when faster, otherwise server snapshots |

Use `--mode server`, `--mode relay`, or `--mode adaptive` to choose the initial mode.
`--no-lmp` means Server. Clients launched in Mesh or Random also retain that option.

### Run presets

Run presets start a local server and several automatically connected clients in
a tiled desktop layout. Client grids are written as columns × rows. Without a
`server-` prefix the server is headless; with it, the server window occupies the
full-height first column.

| Command | Server window | Layout |
| --- | --- | --- |
| `./run.sh --2x1` | headless | 2 clients side by side |
| `./run.sh --2x2` | headless | 4 clients in a 2 × 2 grid |
| `./run.sh --3x2` | headless | 6 clients in a 3 × 2 grid |
| `./run.sh --server-1x2` | left column | 2 clients stacked on the right |
| `./run.sh --server-2x2` | left column | 4 clients in a 2 × 2 grid on the right |

Add `--spatial` to any preset to assign interest cells automatically as players move.
For example, run `./run.sh --server-2x2 --spatial` and open **Network → Interests**
to see the 5 × 5 cell grid. Presets use one global group by default.

Add `release` after a preset name for an optimized build, and use
`./run.sh --list` to print the available presets. LMP is on by default: preset
clients run in `adaptive` mode. Name another mode after the preset
(`./run.sh --server-1x2 relay`, `mesh` or `random`; `release relay` works too), or
`no-lmp` to run them server-only, where remote players move only when the
server's snapshots do and a large processing delay shows in full. A single client
takes `--mode <mode>` or `--no-lmp` the same way. The launcher fits the grid to
the usable area of the active desktop (excluding the macOS menu bar and Dock,
the Windows taskbar, or the X11 work area) and stops the server when all client
windows close or on Ctrl-C. Logs and a `state.json` placement report are
written to `.tmp/presets/<preset>/`.

Clients start one at a time and the launcher waits for each to join before
opening the next, so window focus ends on the last client (the bottom-right
slot). On Windows and X11 the launcher also enforces the final outer frame
rectangle and activates that last window directly; on X11 it sends the EWMH
move/resize and active-window requests and corrects for the window manager's
decoration handling. `python3 tools/test_run_presets.py` checks every preset's
window count, placement, focus, join logs and shutdown cleanup.

On Wayland desktops that also provide XWayland, presets use X11 so window
placement can be enforced. Pure Wayland does not allow applications to position
top-level windows; clients still launch, but the compositor chooses their
positions.

Manual commands:

```sh
common/c3/c3c build server
common/c3/c3c build client
common/c3/c3c test
```

## Server options

```text
server [--headless] [--bind <address>] [--port <port>] [--window <x> <y> <w> <h>]
       [--processing-delay <ms>] [--trace <file>] [--spatial]
       [--impair server[:<port>][@<start ms>]=<delay ms>[/<jitter ms>[/<loss %>]]]...
```

`--spatial` derives movement interests from 200 × 200 cells; `--impair` injects
seeded delay, jitter and loss beneath ENet for trials; `--trace` writes a
JSON-lines trace.

Defaults are `127.0.0.1:8080`. Use `--bind 0.0.0.0` to accept connections from
other machines. The server assigns each client an ID, spawn position, and color.
The port uses UDP. A disconnect event frees the player slot, and ENet
detects unreachable peers through its timeout mechanism. Use matching client
and server builds. Older HTTP releases are incompatible with this protocol.

## Controls

- `W` / up, `S` / down, `A` / left, `D` / right move the client's own box.
- The local box stays centered with a white border as the grid scrolls.
- Edge markers show the direction and ID of players outside the view.
- Close the window to leave.

Movement starts and stops on the next 60 Hz input tick. The client immediately
predicts its own position and replays unacknowledged directions from each
confirmed position. Remote players interpolate on a timeline two snapshots
behind the server. The server window draws the current simulation directly.

On the client, **Show server positions** outlines the latest received
coordinates. The gap between an outline and its box shows how far prediction
or remote interpolation differs from the latest snapshot.

**Sending delay** and **Receiving delay** independently hold outgoing and incoming
datagrams on both server and direct peer connections. ENet measures these delays in
its round trips. **Processing delay** defers admission and movement on the server.
Each control accepts 0 to 2000 ms. Large combined delays can trigger timeouts.

## ENet networking

ENet 1.3.18 is compiled into both executables from `common/vendor/enet/` using the
C3 bindings in `common/bindings/enet/`. Building requires a C compiler. No separate
ENet installation or runtime library is required.

The server owns one player per connected peer, up to 32. It simulates at
60 Hz and sends independent snapshots at 30 Hz. Client and server use the same
movement function, with a speed of 210 world units per second and normalized
diagonals. The server allows one movement step per player per tick.

| ENet channel | Delivery | Payload |
| --- | --- | --- |
| 0 | Unreliable, sequenced | Newest input sequence and up to six consecutive directions |
| 1 | Unreliable, sequenced | Server tick and absolute world with per-player coverage |
| 2 | Unreliable, unsequenced | LMP previews (direct or server-relayed) and RTT probes |
| 3 | Reliable, ordered | LMP control: membership, discovery, grants, timing, recovery |
| 4 | Reliable, ordered | LMP generic event submissions and canonical outcomes |

Connect data identifies protocol version 3 (`0x4c4d5003`); peer-to-peer links
use `0x4c4d5083`. Inputs carry a 64-bit sequence followed by one byte per
direction, oldest first. The byte is `(dx + 1) * 3 + dy + 1` for components in
−1, 0, 1. Clients repeat recent unacknowledged commands. The server ignores
duplicates, skips gaps beyond the history window and identifies the player by
peer. It never accepts client coordinates. If input runs out, movement stops.

Snapshots contain a 32-bit recipient ID, a 64-bit server tick and one record per
player: 32-bit ID, two 16-bit coordinates at 1/64 world unit precision and the
64-bit input sequence the server has consumed through (its coverage). Integers
use network byte order. Colors derive from IDs. A 32-player snapshot is 524
bytes before transport headers. Losing a snapshot does not affect decoding the
next one. Channels 2 to 4 carry the LMP envelope described in
[docs/lmp.md](docs/lmp.md).

To verify a running server without opening a window, use
`./client --probe 127.0.0.1 8080`. The probe joins, sends two moves, checks
the acknowledged position and disconnects.

## Toolchain

The project-local compiler, formatter, and language server live in `common/c3/`:

- `common/c3/c3c`
- `common/c3/c3fmt`
- `common/c3/c3_ls`

Run `./setup.sh` to download and install them. Setup unpacks the latest
precompiled release archives into `common/c3/`.

On macOS, if an archive was downloaded through a browser, approve the unpacked
binaries once before running them:

```sh
xattr -d com.apple.quarantine /path/to/repo/common/c3/c3c
xattr -d com.apple.quarantine /path/to/repo/common/c3/c3fmt
xattr -d com.apple.quarantine /path/to/repo/common/c3/c3_ls
```

## Development

On macOS, install the Xcode command line tools.

```sh
./setup.sh
./run.sh server
```

`common/c3/c3fmt --help` and `common/c3/c3_ls --version` work after setup.

`setup.sh` is repeatable machine setup. `run.sh` builds and runs one target
with `build/<preset>/` as its working directory; run presets are orchestrated
by `.dev/scripts/run_preset.py`. Setup without `--clean` reuses `common/c3/`, fetched
libraries, and build output. `--clean` discards `common/c3/`, `build/`, and
downloaded toolchain archives and downloads the compiler fresh.

## Editors

Both editors use the repository-local binaries in `common/c3/`; no PATH changes or
global tool installs are required. Run `./setup.sh` first so `c3c`, `c3fmt`,
and `c3_ls` exist.

The integrations are vendored under `.dev/editors/lmp/`:

- `.dev/editors/lmp/c3-zed-integration/`
- `.dev/editors/lmp/c3-vscode-integration/`

The tracked `.zed/` and `.vscode/` directories provide identical build, run,
test, format, and debug workflows.

### Zed

1. Open the command palette and choose `zed: extensions`.
2. Choose `Install Dev Extension` and select
   `.dev/editors/lmp/c3-zed-integration/` (or run
   `./.dev/scripts/editors.sh zed-path` to print the absolute path).
3. Uninstall the registry `C3` extension if it is installed. Both extensions
   register the `c3` language, and duplicates produce conflicting syntax and
   language server behavior.

The extension supplies syntax highlighting, `c3_ls` integration, outline, text
objects, and bracket matching. `.zed/settings.json` enables format on save with
`c3fmt`, and `.zed/tasks.json` provides the build, run, test, format, and setup
tasks. `.zed/debug.json` starts CodeLLDB on the debug executable.

### VS Code

1. Build and install the VSIX:

   ```sh
   ./.dev/scripts/editors.sh build-vscode
   ./.dev/scripts/editors.sh install-vscode
   ```

2. Uninstall the official `c3.vscode-c3` extension. Both extensions register
   the `c3` language and would otherwise fight over the language client.
3. Open the repository. `.vscode/settings.json` points the extension at
   `common/c3/c3_ls`, `common/c3/c3c`, and `common/c3/c3fmt`; `.vscode/tasks.json` and
   `.vscode/launch.json` provide the same workflows as Zed.

The extension also supports workspace-relative paths in `c3.lsp.path`,
`c3.lsp.compilerPath`, `c3.format.path`, and `c3.stdlib-path`, including
`${workspaceFolder}`, `${workspaceRoot}`, `~`, and relative paths. When those
settings are empty it prefers `<workspace>/common/c3/` and falls back to a managed
download outside this repository.

`./.dev/scripts/editors.sh build-vscode` runs `npm ci` and `npm run build`,
writing `.dev/editors/lmp/c3-vscode-integration/c3-vscode-integration.vsix`.

## Dependencies

Edit `project.json` (`"dependencies"` and `"dependency-search-paths"`) to add
C3 libraries, then run `common/c3/c3c project fetch <library>` or `./setup.sh`.
Installed `.c3l` libraries reside in `common/lib/`.
For a fresh setup from clean downloads, run `./setup.sh --clean`.
**Warning:** this deletes `common/c3/` and `build/`, including local changes inside
those directories. Source files and `.git` remain intact. Use
`./setup.sh release --clean` for a clean release setup.

## Git

Releases are built from `main`. From the main commit you want to release,
create a tag that matches the version in `project.json`.

```sh
git tag -a v0.1.0 -m "Release v0.1.0"
git push --atomic origin main v0.1.0
```

If the commit is already on GitHub, push the tag and run **Release executables**
on `main` from the Actions tab. The workflow publishes the GitHub release
after all three platforms build and pass the tests.

On `staging`, changes to release tooling run **Test release packages on
staging**. Its artifacts include the built archives, logs, and Linux and
Windows window captures.

The **Verify released executables** workflow downloads the published packages,
tests the headless server on all three platforms, and runs the GUI client and
server together on Linux and Windows. Its verification artifacts contain the
two window screenshots for each GUI platform and the process logs.

GitHub Actions validates this project on macOS and Linux. Import
`.github/rulesets/protect-main.json` in GitHub Settings → Rules → Rulesets
to require the `Required validation` check before merging into `main`.
Tracking the JSON alone does not activate branch protection.

If no repository exists, run inside this project:

```sh
git init -b main
git config user.name "Your Name"
git config user.email "you@example.com"
git add .
git commit -m "Initial commit"
git remote add origin <repository-url>
```

For an existing repository, use `git remote -v` to inspect the remote. Use
`git remote set-url origin <repository-url>` to change it, or
`git remote add origin <repository-url>` when none exists.
