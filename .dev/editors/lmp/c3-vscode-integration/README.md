# LMP C3 for VS Code

C3 language support for the Latency Masking Protocol repository, forked from
[`c3lang/vscode-c3`](https://github.com/c3lang/vscode-c3).

This extension provides:

- Syntax highlighting, snippets, and language configuration for `.c3`, `.c3i`,
  and `.c3t` files.
- `c3_ls` language server integration.
- `c3fmt` document formatting.
- LLDB/GDB debugging through the contributed `c3` debugger type.

The fork adds workspace-aware path resolution and prefers the repository-local
binaries in `common/c3/`:

| Setting | Repository default |
| --- | --- |
| `c3.lsp.path` | `${workspaceFolder}/common/c3/c3_ls` |
| `c3.lsp.compilerPath` | `${workspaceFolder}/common/c3/c3c` |
| `c3.format.path` | `${workspaceFolder}/common/c3/c3fmt` |
| `c3.stdlib-path` | unset; `c3_ls` finds it from the compiler |

Paths support `${workspaceFolder}`, `${workspaceRoot}`, a leading `~`, and
relative paths resolved against the first workspace folder. When a path setting
is empty, the extension uses the matching binary in `<workspace>/common/c3/` if it
exists, then falls back to the binary it downloads and manages. The managed
fallback keeps the extension usable outside this repository.

## Repository setup

1. From the repository root, run `./setup.sh` so `common/c3/c3c`, `common/c3/c3fmt`, and
   `common/c3/c3_ls` exist.
2. Build and install the extension:

   ```sh
   ./.dev/scripts/editors.sh build-vscode
   ./.dev/scripts/editors.sh install-vscode
   ```

3. Uninstall the official `c3.vscode-c3` extension. Both extensions register the
   same `c3` language, and duplicate registrations produce conflicting
   highlighting and language server clients.
4. Open the repository. The committed `.vscode/settings.json`,
   `.vscode/tasks.json`, and `.vscode/launch.json` configure formatting, tasks,
   and debugging.

## Building from source

```sh
npm ci
npm run build
```

The VSIX is written to `c3-vscode-integration.vsix`.

Run the path resolver unit tests with:

```sh
npm run test:unit
```

## Language server and formatter

`c3.lsp.enable` and `c3.format.enable` toggle the two features. When their path
settings are empty, the extension downloads and manages both binaries, keeping
them up to date. `c3.tools.checkForUpdate` controls the automatic update checks.

### Commands

| Command | Purpose |
| --- | --- |
| `C3: Re-download tools (c3-lsp and c3fmt)` | Deletes the managed binaries and downloads the latest release of each. |
| `C3: Check for tool updates` | Runs the update check on demand and reports the result. |

Both commands restart the language server and re-register the formatter
afterwards, so no window reload is needed.

## Debugging

The contributed `c3` debugger type drives `lldb-dap` on macOS and GDB 14+ with
DAP support elsewhere. The committed launch configuration builds the debug
preset and starts `build/debug/latency-masking-protocol`.

## Issues and contributing

This is a repository-local fork. Make changes in
`.dev/editors/lmp/c3-vscode-integration/` and keep the diff from upstream limited to
path resolution and metadata where possible.
