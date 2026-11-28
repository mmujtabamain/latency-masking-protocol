#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
. "$project_root/.dev/scripts/development.sh"

if [ ! -x "$project_root/.c3/c3c" ]; then
    echo "Error: Development dependencies are not set up. Run setup.sh first." >&2
    exit 1
fi

if [ "$#" -lt 1 ]; then
    echo "Usage: $0 <server|client> [debug|release] [--] [args...]" >&2
    exit 1
fi

target=$1
shift
case "$target" in
    server|client) ;;
    *)
        echo "Error: Choose the server or client target." >&2
        exit 1
        ;;
esac

requested_preset=debug
if [ "$#" -gt 0 ]; then
    case "$1" in
        debug|release)
            requested_preset=$1
            shift
            ;;
    esac
fi

if [ "$#" -gt 0 ] && [ "$1" = "--" ]; then
    shift
fi

preset=$(resolve_development_preset "$requested_preset")
build_development_project "$project_root" "$preset" "$target"

executable_path="$project_root/build/$preset/$target"
if [ ! -x "$executable_path" ]; then
    echo "Error: Built executable not found at $executable_path." >&2
    exit 1
fi

printf '%s\n' "-- Running $target ($preset)"
cd "$project_root/build/$preset"
exec "$executable_path" "$@"
