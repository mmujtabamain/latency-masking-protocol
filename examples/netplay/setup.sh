#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo_root=$(CDPATH= cd -- "$project_root/../.." && pwd)
. "$project_root/scripts/development.sh"

requested_preset=debug
clean_setup=OFF
for argument in "$@"; do
    case "$argument" in
        --clean) clean_setup=ON ;;
        debug|release) requested_preset=$argument ;;
        *) echo "Usage: $0 [debug|release] [--clean]" >&2; exit 1 ;;
    esac
done

preset=$(resolve_development_preset "$requested_preset")

if [ "$clean_setup" = "ON" ]; then
    echo "WARNING: Clean setup deletes common/c3, build, and downloaded C3 archives, including local changes in those directories." >&2
    "$repo_root/.dev/scripts/toolchain.sh" clean
    rm -rf "$project_root/build"
fi

if [ ! -f "$project_root/project.json" ]; then
    echo "Error: Missing project.json in $project_root." >&2
    exit 1
fi

mkdir -p "$repo_root/common/lib"

printf '%s\n' "-- Checking C3 toolchain ($preset)"
"$repo_root/.dev/scripts/toolchain.sh" ensure c3c
"$repo_root/.dev/scripts/toolchain.sh" ensure c3fmt
"$repo_root/.dev/scripts/toolchain.sh" ensure c3_ls
"$repo_root/common/c3/c3c" --version >/dev/null

printf '%s\n' "-- Checking C3 dependencies"
(cd "$project_root" && "$repo_root/common/c3/c3c" project fetch >/dev/null)

build_development_project "$project_root" "$preset" all
printf '%s\n' "-- Netplay example setup complete ($preset)"
