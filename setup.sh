#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

clean_setup=OFF
for argument in "$@"; do
    case "$argument" in
        --clean) clean_setup=ON ;;
        *) echo "Usage: $0 [--clean]" >&2; exit 1 ;;
    esac
done

# execute .dev/scripts/setup.sh from project root
exec "$project_root/.dev/scripts/setup.sh" "$clean_setup"
