# Latency Masking Protocol

C3 executable with the `project.json` target `latency-masking-protocol`.

## GPUI bindings

The `gpui` module under `bindings/gpui/` provides a fluent C3 API over the
vendored GPUI.NET native host. The acceptance example in `src/main.c3` opens a
native window, renders a dark background, and centers a rounded blue box.

Build the native host once with `./native/build_host.sh`, then run the
application with `./run.sh`.

- [docs/architecture.md](docs/architecture.md)
- [docs/abi.md](docs/abi.md)
- [docs/packaging.md](docs/packaging.md)
- [docs/performance.md](docs/performance.md)

Runnable examples live under `examples/`:

- `dashboard` — cards, text, borders, padding, and gaps.
- `counter` — click callbacks, state, and explicit invalidation.
- `input` — retained text input with change dispatch.
- `scroll` — retained scrolling with a scrollbar.
- `list` — a 10,000-item virtualized list with batch rendering.
- `windows` — opening and closing a second native window.
- `package` — a clean project that depends on `dist/gpui.c3l`.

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
./run.sh
```

Pass `release` to either launcher for a release build (`-O3`); debug (`-O0`)
is the default. Manual commands:

```sh
.c3/c3c build
.c3/c3c test
.c3/c3c run
.c3/c3fmt --help
.c3/c3_ls --version
```

`setup.sh` is repeatable machine setup. `run.sh` builds and runs the
`latency-masking-protocol` executable with `build/<preset>/` as its working
directory. Setup without `--clean` reuses `.c3/`, fetched libraries, and build
output. `--clean` discards `.c3/`, `build/`, and downloaded toolchain archives
and downloads the compiler fresh.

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

Sources are discovered recursively in `src/` via `"sources": [ "src/**" ]` in
`project.json`, tests in `test/` via `"test-sources": [ "test/**" ]`, and
`LICENSE` comes from `c3c init`.

Files in `assets/` are copied beside the executable after building in
`setup.sh` / `run.sh`, and the run launcher executes from `build/<preset>/`.
