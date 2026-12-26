#!/usr/bin/env bash
set -euo pipefail

archive=$1
output=$2
tools=$(cd -- "$(dirname -- "$0")" && pwd)
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
bundle=${archive##*/}

case "$archive" in
  *.zip)
    python -m zipfile -e "$archive" "$temp"
    bundle=${bundle%.zip}
    ;;
  *.tar.gz)
    tar -xzf "$archive" -C "$temp"
    bundle=${bundle%.tar.gz}
    ;;
  *)
    echo "Unsupported release archive: $archive" >&2
    exit 1
    ;;
esac

case "$RUNNER_OS" in
  Linux)
    unset WAYLAND_DISPLAY
    if [[ -z ${XDG_RUNTIME_DIR:-} ]]; then
      export XDG_RUNTIME_DIR="$temp/runtime"
      mkdir -m 700 "$XDG_RUNTIME_DIR"
    fi
    drivers=(/usr/share/vulkan/icd.d/lvp_icd*.json)
    test -f "${drivers[0]}"
    export VK_DRIVER_FILES="${drivers[0]}"
    xvfb-run -a -s '-screen 0 1600x1000x24' bash -e -c '
      openbox &
      manager=$!
      picom --backend xrender --config /dev/null &
      compositor=$!
      trap "kill $manager $compositor 2>/dev/null || true" EXIT
      python3 "$@"
    ' bash "$tools/smoke_release.py" "$temp/$bundle" "$output" --gui
    ;;
  Windows)
    python "$tools/smoke_release.py" "$temp/$bundle" "$output" --gui
    ;;
  macOS)
    python3 "$tools/smoke_release.py" "$temp/$bundle" "$output"
    ;;
  *)
    echo "Unsupported runner OS: $RUNNER_OS" >&2
    exit 1
    ;;
esac
