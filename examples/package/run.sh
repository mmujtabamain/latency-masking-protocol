#!/bin/sh

set -eu

example=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root=$(CDPATH= cd -- "$example/../.." && pwd)
preset=${1:-debug}

case "$preset" in
    debug) opt=-O0 ;;
    release) opt=-O3 ;;
    *)
        echo "usage: $0 [debug|release]" >&2
        exit 2
        ;;
esac

cd "$example"
"$root/.c3/c3c" build "$opt" -q
export GPUI_DOTNET_LIB="$root/dist/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib"
cd "$example/build"
exec ./package_demo
