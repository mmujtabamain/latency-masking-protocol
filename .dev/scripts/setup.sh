#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)

clean_setup=OFF
for argument in "$@"; do
    case "$argument" in
        --clean|ON) clean_setup=ON ;;
        OFF) ;;
        *) echo "Usage: $0 [--clean]" >&2; exit 1 ;;
    esac
done

if [ "$clean_setup" = "ON" ]; then
    echo "WARNING: Clean setup deletes common/c3, build, and downloaded C3 archives, including local changes in those directories." >&2
    "$project_root/.dev/scripts/toolchain.sh" clean
fi

if [ ! -f "$project_root/project.json" ]; then
    echo "Error: Missing project.json in $project_root." >&2
    exit 1
fi

mkdir -p "$project_root/common/lib"

printf '%s\n' "-- Checking C3 toolchain"
"$project_root/.dev/scripts/toolchain.sh" ensure c3c
"$project_root/.dev/scripts/toolchain.sh" ensure c3fmt
"$project_root/.dev/scripts/toolchain.sh" ensure c3_ls
"$project_root/common/c3/c3c" --version >/dev/null

printf '%s\n' "-- Checking C3 dependencies"
(cd "$project_root" && "$project_root/common/c3/c3c" project fetch >/dev/null)

printf '%s\n' "-- LMP core setup complete. Run ./run.sh or ./tools/test_protocol.sh to test the protocol."
