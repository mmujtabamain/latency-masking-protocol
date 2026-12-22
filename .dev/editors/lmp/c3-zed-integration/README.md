# LMP C3 for Zed

Zed language support for C3 in the Latency Masking Protocol repository.

This extension provides:

- Tree-sitter syntax highlighting, indentation, brackets, outline, and text
  objects for `.c3`, `.c3i`, and `.c3t` files.
- `c3_ls` language server integration using the repository-local
  `common/c3/c3_ls` and `common/c3/c3c` binaries.

## Install

1. Run `./setup.sh` in the repository root so `common/c3/c3_ls` exists.
2. Open Zed's command palette and choose `zed: extensions`.
3. Choose `Install Dev Extension` and select this directory:
   `.dev/editors/lmp/c3-zed-integration`.
4. Uninstall the registry `C3` extension if it is installed, so the two
   extensions do not register the same language.

## Toolchain lookup

The extension runs a small shell wrapper that:

1. Prefers `<repo>/common/c3/c3_ls`.
2. Falls back to `c3_ls` on `PATH`.
3. Passes `--compiler-path <repo>/common/c3/c3c` when the compiler exists.

If `c3_ls` cannot be found, the language server fails with a message telling
you to run `./setup.sh`.
