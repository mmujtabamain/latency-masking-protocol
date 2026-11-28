# Latency Masking Protocol

A small C3 client/server world built on the `gpui` bindings. The server owns
one box per connected client in a 1000 × 1000 world. The client camera follows
its own box as it moves with WASD or the arrow keys.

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

- `server` — authoritative HTTP server. Opens a GPUI window by default and
  shows the shared world. Pass `--headless` to run without a window.
- `client` — GPUI connect form and world view.

## GPUI bindings

The `gpui` module under `bindings/gpui/` provides a fluent C3 API over the
vendored GPUI.NET native host. Applications construct native elements in C3;
the host performs layout, text shaping, painting, and window management.

Build the native host once with `./native/build_host.sh`, then run either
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

Manual commands:

```sh
.c3/c3c build server
.c3/c3c build client
.c3/c3c test
```

## Server options

```text
server [--headless] [--bind <address>] [--port <port>]
```

Defaults are `127.0.0.1:8080`. Use `--bind 0.0.0.0` to accept connections from
other machines. The server assigns each client an ID, spawn position, and color.
Clients are removed after five seconds without a request.

## Controls

- `W` / up, `S` / down, `A` / left, `D` / right move the client's own box.
- The local box stays centered with a white border as the grid scrolls.
- Edge markers show the direction and ID of players outside the view.
- Close the window to leave.

Movement accelerates and eases to a stop on key release. The client predicts
its own motion and interpolates the camera. The server acknowledges applied
deltas, and the client replays pending movement from the confirmed position.
Other players interpolate toward positions reconstructed from server deltas.
A full coordinate sync resets the baseline every 10 seconds.

Enable **Show server positions** in any window to see colored outlines at
the authoritative positions. Each client shows the latest positions it
reconstructed from the server feed, including its own box. The server shows
its current simulation positions.

Each client window has its own **Sending delay**. The client waits that long
before sending a join or movement request. The server window has one
**Processing delay**, which the server waits before applying each received
join or movement request. Both settings start at zero and accept whole numbers
from 0 to 2000 ms. Select **Apply** or press Enter in the field to set a value.
The movement feed keeps polling during both delays.

## HTTP API

The server speaks a minimal HTTP/1.1 keep-alive protocol with
`Content-Length`. Responses are plain text: the first line is the requesting
client ID, followed by one `id x y color` line per box.

| Request | Body | Response |
| --- | --- | --- |
| `POST /join` | empty | world with the new client ID |
| `POST /input` | `id dx dy [dx dy ...]`, up to 256 ordered moves with components `-1..1` | world after applying the batch |
| `POST /motion` | `id` with up to 256 pixel-delta pairs, each component `-7..7` | ordered player changes and a cumulative count of applied deltas |
| `POST /leave` | `id` | `ok` |
| `GET /state` | — | world with client ID `0` |
| `GET /health` | — | `ok` |

On the same connection as `/join`, `/motion` sends a `D id applied` header
followed by `M id dx dy` for movement, `+ id x y color` for a new player, or
`- id` for a departure. Every 10 seconds the next poll gets an `S id applied`
checkpoint containing absolute `+` records for all active players.

Example:

```sh
curl -X POST http://127.0.0.1:8080/join
curl -X POST -d '1 1 0' http://127.0.0.1:8080/input
curl http://127.0.0.1:8080/state
```

## Toolchain

The project-local compiler, formatter, and language server live in `.c3/`:

- `.c3/c3c`
- `.c3/c3fmt`
- `.c3/c3_ls`

Run `./setup.sh` to download and install them. Setup unpacks the latest
precompiled release archives into `.c3/`.

On macOS, if an archive was downloaded through a browser, approve the unpacked
binaries once before running them:

```sh
xattr -d com.apple.quarantine /path/to/repo/.c3/c3c
xattr -d com.apple.quarantine /path/to/repo/.c3/c3fmt
xattr -d com.apple.quarantine /path/to/repo/.c3/c3_ls
```

## Development

On macOS, install the Xcode command line tools.

```sh
./setup.sh
./run.sh server
```

`.c3/c3fmt --help` and `.c3/c3_ls --version` work after setup.

`setup.sh` is repeatable machine setup. `run.sh` builds and runs one target
with `build/<preset>/` as its working directory. Setup without `--clean`
reuses `.c3/`, fetched libraries, and build output. `--clean` discards `.c3/`,
`build/`, and downloaded toolchain archives and downloads the compiler fresh.

## Editors

Both editors use the repository-local binaries in `.c3/`; no PATH changes or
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
   `.c3/c3_ls`, `.c3/c3c`, and `.c3/c3fmt`; `.vscode/tasks.json` and
   `.vscode/launch.json` provide the same workflows as Zed.

The extension also supports workspace-relative paths in `c3.lsp.path`,
`c3.lsp.compilerPath`, `c3.format.path`, and `c3.stdlib-path`, including
`${workspaceFolder}`, `${workspaceRoot}`, `~`, and relative paths. When those
settings are empty it prefers `<workspace>/.c3/` and falls back to a managed
download outside this repository.

`./.dev/scripts/editors.sh build-vscode` runs `npm ci` and `npm run build`,
writing `.dev/editors/lmp/c3-vscode-integration/c3-vscode-integration.vsix`.

## Dependencies

Edit `project.json` (`"dependencies"` and `"dependency-search-paths"`) to add
C3 libraries, then run `.c3/c3c project fetch <library>` or `./setup.sh`.
Installed `.c3l` libraries reside in `lib/`.
For a fresh setup from clean downloads, run `./setup.sh --clean`.
**Warning:** this deletes `.c3/` and `build/`, including local changes inside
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

## Sources and assets

Sources are discovered recursively in `src/shared/`, `src/server/`, and
`src/client/` via target source lists in `project.json`. Tests live in `test/`
via `"test-sources": [ "test/**" ]`, and `LICENSE` comes from `c3c init`.

Files in `assets/` are copied beside the executables after building in
`setup.sh` / `run.sh`, and the run launcher executes from `build/<preset>/`.
