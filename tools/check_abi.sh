#!/bin/sh

set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
constants="$root/common/bindings/gpui/abi/generated/constants.c3"
style_ops="$root/common/bindings/gpui/api/generated/style_ops.c3"
scratch=$(mktemp -d)

cp "$constants" "$scratch/constants.c3"
cp "$style_ops" "$scratch/style_ops.c3"
python3 "$root/tools/gen/generate.py" >/dev/null

if ! cmp -s "$scratch/constants.c3" "$constants"; then
    echo "generated semantic constants were stale; review $constants" >&2
    rm -rf "$scratch"
    exit 1
fi
if ! cmp -s "$scratch/style_ops.c3" "$style_ops"; then
    echo "generated style operations were stale; review $style_ops" >&2
    rm -rf "$scratch"
    exit 1
fi
rm -rf "$scratch"

"$root/common/c3/c3fmt" --check "$root/protocol" "$root/common/bindings" "$root/common/test" "$root/examples" "$root/tools/scale"
python3 "$root/tools/check_semantics.py"
(cd "$root/examples/netplay" && "$root/common/c3/c3c" test)

echo "ABI and protocol checks passed"
