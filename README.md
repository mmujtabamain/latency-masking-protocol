# Latency Masking Protocol

The Latency Masking Protocol (LMP) is a transport-independent C3 core for speculative
delivery. A publisher sends each operation to the authoritative server and, when it holds a
direct grant, may also send a preview to an interested subscriber. The subscriber shows
previews provisionally and settles them when the server's verdict or coverage arrives. The
server remains the only authority.

This repository's root is the LMP protocol core, its C ABI and its protocol tooling.
Runnable consumers live under `examples/`.

## Protocol model (wire version 4)

The core is sans-I/O: it never reads a clock, opens a socket or knows application state.
An adapter hands it bytes and monotonic timestamps and drains its outbox.

- Every operation is an **element** identified by `(publisher session, stream, sequence)`.
- **Submissions** go upstream on stream channels; the server answers each with a **verdict**
  (accepted with a digest, or rejected) or canonical outcome.
- Ordered element streams settle by **coverage**: a snapshot, checkpoint or coverage record
  covers every sequence at or below a watermark, so consumers replay only the pending
  elements above it.
- **Grants** authorize previews on direct peer links or server-relayed previews; the server
  issues, transfers and revokes them, and receivers validate previews against grants and
  coverage.
- The core keeps only validation watermarks, grants and bounded diagnostics. Consumers own
  their preview/element stores and reconciliation state.

Wire version 4 uses `0x4c4d5004` as connect data (`0x4c4d5084` on peer links) and five ENet
channels: input, snapshot, preview/relay, control and element events. The normative wire
specification is [docs/spec/lmp.md](docs/spec/lmp.md) with conformance vectors in
`docs/spec/`, and the working guide is [docs/lmp.md](docs/lmp.md). The full discovery policy
(`lmp_full`) lives in `protocol/src/full/`.

## Repository layout

| Path | Contents |
| --- | --- |
| `protocol/src/` | Transport-independent LMP core (`lmp`) and full discovery policy (`lmp_full`), using only the C3 standard library |
| `protocol/test/` | Deterministic protocol tests and in-memory simulations |
| `protocol/ffi/` | Core-only flat C ABI, JNI shim and native build script |
| `docs/spec/` | Wire specification and codec conformance vectors |
| `docs/lmp.md`, `docs/plan/`, `docs/eval/` | Working guide, design plan and evaluation report |
| `docs/architecture.md`, `docs/abi.md`, `docs/packaging.md`, `docs/performance.md` | GPUI bindings, ABI, packaging and performance notes |
| `common/bindings/` | C3 bindings for ENet and GPUI used by consumers |
| `common/test/` | Binding and native host tests (compiled by consumer projects) |
| `common/native/`, `common/vendor/`, `common/assets/` | Native GPUI host build scripts, patches, vendored ENet/GPUI and shared assets |
| `common/c3/`, `common/lib/` | Project-local C3 toolchain installed by setup and C3 libraries |
| `examples/netplay/` | Standalone ENet/GPUI client, server, bot and evaluation tools; see [examples/netplay/README.md](examples/netplay/README.md) |
| `examples/mc-mod/` | Minecraft integration using the core C ABI (`protocol/ffi`); see `examples/mc-mod/README.md` |
| `tools/` | Protocol test runner, spec vector source, scale harness and GPUI bindings/packaging tooling |
| `.dev/scripts/` | C3 toolchain setup and editor helpers |

Root `project.json` builds only `protocol/src/**` and tests `protocol/test/**`, plus the
`scale` target from `tools/scale/`. It does not compile ENet, GPUI or either example.

## Setup and protocol tests

Install the project-local C3 toolchain (`common/c3/c3c`, `c3fmt`, `c3_ls`) and fetch C3
dependencies:

```sh
./setup.sh
```

`setup.sh` only prepares the C3 toolchain and dependencies for the protocol core. It does
not build examples or stage GPUI assets. Use `./setup.sh --clean` to discard `common/c3/`,
`build/` and downloaded toolchain archives and start fresh.

Run the protocol tests:

```sh
./run.sh                  # same as ./tools/test_protocol.sh
sh tools/test_protocol.sh
common/c3/c3c test        # root project, protocol tests only
```

`./tools/test_protocol.sh` compiles `protocol/src` and `protocol/test` without ENet or GPUI
and currently runs 51 deterministic tests. Build or run the discovery scale harness with:

```sh
./run.sh scale
# or
common/c3/c3c build scale && ./build/scale/scale
```

`tools/spec/vectors.c3` regenerates the codec conformance vectors and
`tools/check_semantics.py`, `tools/gen/`, `tools/check_abi.sh`, `tools/package.sh` and
`tools/patch_macho.py` are GPUI binding/packaging tools. They operate on
`common/bindings/gpui` and the native host; the example project compiles the binding tests
in `common/test/`.

## Examples

### Netplay demo

`examples/netplay` is a self-contained C3 project consuming the core over ENet with a GPUI
window. It owns its project file, build directory, runner, presets, tests and tools.

```sh
cd examples/netplay
./setup.sh
./run.sh server          # GUI server on 127.0.0.1:8080
./run.sh client          # client with a connect form
sh tools/test_net.sh     # build server/client/bot/scale and run netplay tests
```

See [examples/netplay/README.md](examples/netplay/README.md) for modes, run presets,
per-client LMP, server options, evaluation tools and milestone gates. The release archives
published from this repository package the netplay example executables and the GPUI runtime.

### Minecraft mod

`examples/mc-mod` is a separate Gradle project that talks to the LMP core through the C ABI
and JNI shim under `protocol/ffi/`. See `examples/mc-mod/README.md`.

## GPUI bindings

The `gpui` module under `common/bindings/gpui/` provides a fluent C3 API over the vendored
GPUI.NET native host. Applications construct native elements in C3; the host performs
layout, text shaping, painting and window management. Build the native host once with
`./common/native/build_host.sh` before running a GUI consumer.

- [docs/architecture.md](docs/architecture.md)
- [docs/abi.md](docs/abi.md)
- [docs/packaging.md](docs/packaging.md)
- [docs/performance.md](docs/performance.md)

## Toolchain and editors

The project-local compiler, formatter and language server live in `common/c3/` after
`./setup.sh`:

- `common/c3/c3c`
- `common/c3/c3fmt`
- `common/c3/c3_ls`

On macOS, if an archive was downloaded through a browser, approve the unpacked binaries once:

```sh
xattr -d com.apple.quarantine /path/to/repo/common/c3/c3c
xattr -d com.apple.quarantine /path/to/repo/common/c3/c3fmt
xattr -d com.apple.quarantine /path/to/repo/common/c3/c3_ls
```

`setup.sh` is repeatable. `--clean` deletes `common/c3/`, `build/` and downloaded toolchain
archives; source files and `.git` remain intact.

The editor integrations are vendored under `.dev/editors/lmp/`:

- `.dev/editors/lmp/c3-zed-integration/`
- `.dev/editors/lmp/c3-vscode-integration/`

The tracked `.zed/` and `.vscode/` directories provide build, test, format and debug
workflows for the protocol core (`run.sh` and `tools/test_protocol.sh`, scale target).

### Zed

1. Open the command palette and choose `zed: extensions`.
2. Choose `Install Dev Extension` and select
   `.dev/editors/lmp/c3-zed-integration/` (or run
   `./.dev/scripts/editors.sh zed-path` to print the absolute path).
3. Uninstall the registry `C3` extension if it is installed. Both extensions register the
   `c3` language, and duplicates produce conflicting syntax and language server behavior.

### VS Code

1. Build and install the VSIX:

   ```sh
   ./.dev/scripts/editors.sh build-vscode
   ./.dev/scripts/editors.sh install-vscode
   ```

2. Uninstall the official `c3.vscode-c3` extension. Both extensions register the `c3`
   language and would otherwise fight over the language client.
3. Open the repository. `.vscode/settings.json` points the extension at
   `common/c3/c3_ls`, `common/c3/c3c` and `common/c3/c3fmt`.

## Dependencies

Edit root `project.json` (`"dependencies"` and `"dependency-search-paths"`) to add C3
libraries for the core, then run `common/c3/c3c project fetch <library>` or `./setup.sh`.
Installed `.c3l` libraries reside in `common/lib/`. The netplay example has its own
`examples/netplay/project.json` and dependency-search path; its setup fetches its
dependencies separately.

## Releases and Git

Releases are built from `main`. From the main commit you want to release, create a tag that
matches the version in root `project.json`:

```sh
git tag -a v0.1.0 -m "Release v0.1.0"
git push --atomic origin main v0.1.0
```

GitHub Actions validates the protocol core on macOS and Linux, builds and tests the netplay
example from `examples/netplay`, and publishes archives containing the netplay server,
client, GPUI runtime and shared assets. On `staging`, changes to release tooling run **Test
release packages on staging**; **Verify released executables** downloads the published
packages and smoke-tests them on all three platforms.

If no repository exists, run inside this project:

```sh
git init -b main
git config user.name "Your Name"
git config user.email "you@example.com"
git add .
git commit -m "Initial commit"
git remote add origin <repository-url>
```

For an existing repository, inspect the remote with `git remote -v` and update it with
`git remote set-url origin <repository-url>`.
