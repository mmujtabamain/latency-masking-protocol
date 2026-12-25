#!/bin/sh

set -eu

example_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
repo_root=$(CDPATH= cd -- "$example_root/../.." && pwd)
cd "$example_root/tools/bench"
"$repo_root/common/c3/c3c" build -O3 -q
GPUI_DOTNET_LIB="$repo_root/common/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib" exec ./build/bench
