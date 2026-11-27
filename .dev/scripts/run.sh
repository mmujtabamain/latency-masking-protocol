#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
. "$project_root/.dev/scripts/development.sh"

if [ ! -x "$project_root/.c3/c3c" ]; then
    echo "Error: Development dependencies are not set up. Run setup.sh first." >&2
    exit 1
fi

requested_preset=debug
if [ "$#" -gt 0 ]; then
    case "$1" in
        --)
            shift
            ;;
        *)
            requested_preset=$1
            shift
            if [ "$#" -gt 0 ] && [ "$1" = "--" ]; then
                shift
            fi
            ;;
    esac
fi

preset=$(resolve_development_preset "$requested_preset")
build_development_project "$project_root" "$preset"

executable_path="$project_root/build/$preset/latency-masking-protocol"
if [ ! -x "$executable_path" ]; then
    echo "Error: Built executable not found at $executable_path." >&2
    exit 1
fi

printf '%s\n' "-- Running latency-masking-protocol ($preset)"
cd "$project_root/build/$preset"
exec "$executable_path" "$@"
