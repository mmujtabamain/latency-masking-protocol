#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
. "$project_root/.dev/scripts/development.sh"

c3c=$(c3c_path)
if [ ! -x "$c3c" ]; then
    echo "Error: Development dependencies are not set up. Run setup.sh first." >&2
    exit 1
fi

usage() {
    cat >&2 <<'EOF'
Usage:
  run.sh <server|client> [debug|release] [--] [args...]
  run.sh --<preset> [debug|release]
  run.sh --list

Presets open a local server and several automatically connected clients in a
tiled desktop layout. Run `run.sh --list` to see the available layouts.
EOF
}

find_python() {
    for candidate in python3 python; do
        if command -v "$candidate" >/dev/null 2>&1 &&
            "$candidate" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 8) else 1)' >/dev/null 2>&1; then
            printf '%s\n' "$candidate"
            return 0
        fi
    done
    return 1
}

if [ "$#" -lt 1 ]; then
    usage
    exit 1
fi

case "$1" in
    --list)
        python_cmd=$(find_python) || {
            echo "Error: Python 3.8 or newer is required for run presets." >&2
            exit 1
        }
        exec "$python_cmd" "$project_root/.dev/scripts/run_preset.py" --list
        ;;
    --help|-h)
        usage
        exit 0
        ;;
    --?*)
        preset_name=${1#--}
        shift
        requested_preset=debug
        if [ "$#" -gt 0 ]; then
            case "$1" in
                debug|release)
                    requested_preset=$1
                    shift
                    ;;
            esac
        fi
        if [ "$#" -gt 0 ]; then
            usage
            exit 1
        fi
        python_cmd=$(find_python) || {
            echo "Error: Python 3.8 or newer is required for run presets." >&2
            exit 1
        }
        if ! "$python_cmd" "$project_root/.dev/scripts/run_preset.py" --check "$preset_name"; then
            exit 1
        fi
        preset=$(resolve_development_preset "$requested_preset")
        build_development_project "$project_root" "$preset" all
        cd "$project_root"
        exec "$python_cmd" "$project_root/.dev/scripts/run_preset.py" "$preset_name" \
            --root "$project_root" --build-preset "$preset"
        ;;
esac

target=$1
shift
case "$target" in
    server|client) ;;
    *)
        echo "Error: Choose the server or client target." >&2
        usage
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

suffix=""
if is_windows_host; then
    suffix=".exe"
fi
executable_path="$project_root/build/$preset/$target$suffix"
if [ ! -x "$executable_path" ]; then
    echo "Error: Built executable not found at $executable_path." >&2
    exit 1
fi

printf '%s\n' "-- Running $target ($preset)"
cd "$project_root/build/$preset"
exec "$executable_path" "$@"
