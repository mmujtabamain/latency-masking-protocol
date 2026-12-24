#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
. "$project_root/.dev/scripts/development.sh"

requested_preset=debug
clean_setup=OFF
for argument in "$@"; do
    case "$argument" in
        --clean|ON) clean_setup=ON ;;
        OFF) ;;
        debug|release) requested_preset=$argument ;;
        *) requested_preset=$argument ;;
    esac
done

preset=$(resolve_development_preset "$requested_preset")

if [ "$clean_setup" = "ON" ]; then
    echo "WARNING: Clean setup deletes common/c3, build, and downloaded C3 archives, including local changes in those directories." >&2
    "$project_root/.dev/scripts/toolchain.sh" clean
fi

if [ ! -f "$project_root/project.json" ]; then
    echo "Error: Missing project.json in $project_root." >&2
    exit 1
fi

mkdir -p "$project_root/common/lib"

printf '%s\n' "-- Checking C3 toolchain ($preset)"
"$project_root/.dev/scripts/toolchain.sh" ensure c3c
"$project_root/.dev/scripts/toolchain.sh" ensure c3fmt
"$project_root/.dev/scripts/toolchain.sh" ensure c3_ls
"$project_root/common/c3/c3c" --version >/dev/null

printf '%s\n' "-- Checking C3 dependencies"
"$project_root/common/c3/c3c" project fetch >/dev/null

build_development_project "$project_root" "$preset" all
printf '%s\n' "-- Setup complete ($preset)"
