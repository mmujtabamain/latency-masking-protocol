#!/bin/sh

set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
work="$root/.tmp/package"
dist="$root/dist"

rm -rf "$work"
mkdir -p "$work/src"
cp -R "$root/common/bindings/gpui/." "$work/src/"

cat > "$work/project.json" <<'EOF'
{
  "langrev": "1",
  "version": "0.1.0",
  "sources": [ "src/**" ],
  "build-dir": "build",
  "output": "build",
  "targets": {
    "gpui": {
      "type": "source-lib",
    },
  },
  "single-module": true,
  "opt": "O0",
}
EOF

cd "$work"
"$root/common/c3/c3c" build gpui

mkdir -p "$dist/native/prebuilt/macos-aarch64"
cp "$work/build/gpui.c3l" "$dist/gpui.c3l"
cp "$root/common/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib" \
    "$dist/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib"

echo "packaged $dist/gpui.c3l and native dylib"
