#!/bin/sh

set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
constants="$root/bindings/gpui/abi/generated/constants.c3"
snapshot=$(mktemp)

cp "$constants" "$snapshot"
python3 "$root/tools/gen/generate.py" >/dev/null

if ! cmp -s "$snapshot" "$constants"; then
    rm -f "$snapshot"
    echo "generated semantic constants were stale; review $constants" >&2
    exit 1
fi
rm -f "$snapshot"

"$root/.c3/c3fmt" --check "$root/src" "$root/bindings" "$root/test"
python3 "$root/tools/check_semantics.py"
"$root/.c3/c3c" test

echo "ABI and protocol checks passed"
