#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
vscode_dir="$project_root/.dev/editors/lmp/c3-vscode-integration"
zed_dir="$project_root/.dev/editors/lmp/c3-zed-integration"
vsix="$vscode_dir/c3-vscode-integration.vsix"

usage() {
    cat >&2 <<EOF
Usage: $0 <command>

Commands:
  build-vscode    Install dependencies and build $vsix
  install-vscode  Install the built VSIX into VS Code
  zed-path        Print the Zed dev extension directory
EOF
}

require_command() {
    if ! command -v "$1" >/dev/null 2>&1; then
        echo "Error: $1 is required but was not found on PATH." >&2
        exit 1
    fi
}

find_code() {
    code_bin=$(command -v code 2>/dev/null || true)
    if [ -z "$code_bin" ] && [ -x "/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code" ]; then
        code_bin="/Applications/Visual Studio Code.app/Contents/Resources/app/bin/code"
    fi
    if [ -z "$code_bin" ]; then
        echo "Error: the VS Code 'code' command was not found. Install it from the Command Palette with 'Shell Command: Install code command in PATH'." >&2
        exit 1
    fi
    printf '%s\n' "$code_bin"
}

case "${1-}" in
    build-vscode)
        require_command npm
        (
            cd "$vscode_dir"
            npm ci
            npm run build
        )
        printf '%s\n' "$vsix"
        ;;
    install-vscode)
        if [ ! -f "$vsix" ]; then
            echo "Error: $vsix does not exist. Run '$0 build-vscode' first." >&2
            exit 1
        fi
        code_bin=$(find_code)
        "$code_bin" --install-extension "$vsix" --force
        ;;
    zed-path)
        printf '%s\n' "$zed_dir"
        ;;
    *)
        usage
        exit 1
        ;;
esac
