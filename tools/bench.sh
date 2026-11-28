#!/bin/sh

set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$root/tools/bench"
"$root/.c3/c3c" build -O3 -q
GPUI_DOTNET_LIB="$root/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib" exec ./build/bench
