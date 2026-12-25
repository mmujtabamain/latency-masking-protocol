#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

usage() {
    cat <<'EOF'
Usage: ./run.sh [test|scale]

  test   Build and run the LMP protocol core tests (default)
  scale  Build and run the in-memory discovery scale harness

The protocol core is described in docs/lmp.md and tested by tools/test_protocol.sh.
Runnable examples have their own entry points, for example examples/netplay/run.sh.
EOF
}

case "${1-}" in
    ""|test)
        exec "$project_root/tools/test_protocol.sh"
        ;;
    scale)
        shift
        c3c="$project_root/common/c3/c3c"
        out="$project_root/build/scale"
        mkdir -p "$out/obj" "$out"
        "$c3c" build scale -O0 -g -q --build-dir "$out/obj" --output-dir "$out"
        exec "$out/scale" "$@"
        ;;
    --help|-h)
        usage
        ;;
    *)
        usage >&2
        exit 1
        ;;
esac
