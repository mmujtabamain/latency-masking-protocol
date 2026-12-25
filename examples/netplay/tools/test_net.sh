#!/bin/sh
# Build the netplay example targets and run every networking and LMP test that does not need the
# GPUI native host: unit tests by filter, the ENet release probe and, with --gates, the
# end-to-end milestone gates. Run from anywhere; paths are relative to examples/netplay.
set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
repo_root=$(CDPATH= cd -- "$root/../.." && pwd)
cd "$root"
c3c="$repo_root/common/c3/c3c"
out=build/debug
mkdir -p "$out/obj/server" "$out/obj/client" "$out/obj/bot" "$out/obj/scale" "$out/test-obj"

for target in server bot client scale; do
    "$c3c" build "$target" -O0 -g -q --build-dir "$out/obj/$target" --output-dir "$out"
done

for filter in test_shared_wire test_shared_motion test_shared_impair test_commands test_client_prediction test_client_diagnostics lmp_test; do
    "$c3c" test --build-dir "$out/test-obj" --output-dir "$out" --test-filter "$filter" --test-quiet
done

# The GPUI arena tests need the native host (common/native/build_host.sh); run them when it is built.
if ls "$repo_root"/common/native/prebuilt/*/libgpui_dotnet.* >/dev/null 2>&1; then
    "$c3c" test --build-dir "$out/test-obj" --output-dir "$out" --test-filter test_dashboard --test-quiet
fi

python3 tools/smoke_release.py "$out" build/enet-smoke

if [ "${1:-}" = "--gates" ]; then
    for gate in tools/eval/check_*.py; do
        echo "== $gate"
        python3 "$gate" "$out" "build/gates/$(basename "$gate" .py)"
    done
fi
