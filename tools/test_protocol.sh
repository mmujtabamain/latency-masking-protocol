#!/bin/sh
# Compile only LMP and its tests, without the demo, ENet or GPUI.
set -eu
project_root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$project_root"
. "$project_root/.dev/scripts/development.sh"
mkdir -p build/protocol
exec "$(c3c_path)" compile-test protocol/src/*.c3 protocol/src/full/*.c3 \
    protocol/test/*.c3 protocol/test/full/*.c3 \
    --build-dir build/protocol --output-dir build/protocol "$@"
