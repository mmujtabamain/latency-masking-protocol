#!/bin/sh

set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
host_manifest=crates/gpui-dotnet/hosts/default/Cargo.toml
built_library="$root/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.dylib"
destination="$root/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib"

cd "$root/vendor/gpui-dotnet"
sh eng/build-native.sh "$host_manifest" release

mkdir -p "$(dirname -- "$destination")"

# ld-27106 on macOS 27 can emit an unaligned LC_SYMTAB string pool, which dyld
# rejects. Patch the build output and the copied library, then re-sign both.
codesign --remove-signature "$built_library"
python3 "$root/tools/patch_macho.py" "$built_library" "$built_library"
codesign --force --sign - "$built_library"

cp "$built_library" "$destination"
codesign --force --sign - "$destination"

echo "built $destination"
