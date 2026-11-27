#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

# execute .dev/scripts/run.sh from project root
exec "$project_root/.dev/scripts/run.sh" "$@"
