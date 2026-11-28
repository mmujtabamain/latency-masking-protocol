#!/bin/sh

set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
host_repo="$root/vendor/gpui-dotnet"
host_commit=d27731929f559a2524e8cd8dad7b0a98ad983641
host_manifest=crates/gpui-dotnet/hosts/default/Cargo.toml
built_library="$host_repo/crates/gpui-dotnet/target/release/libgpui_dotnet.dylib"
destination="$root/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib"

if [ ! -d "$host_repo/.git" ]; then
    mkdir -p "$root/vendor"
    git clone https://github.com/akeit0/gpui-dotnet.git "$host_repo"
    git -C "$host_repo" checkout "$host_commit"
    git -C "$host_repo" submodule update --init --recursive
fi

for patch in "$root"/native/patches/*.patch; do
    if git -C "$host_repo" apply --reverse --check "$patch" 2>/dev/null; then
        :
    elif git -C "$host_repo" apply --check "$patch"; then
        git -C "$host_repo" apply "$patch"
    else
        echo "error: could not apply $patch; expected $host_commit without local changes" >&2
        exit 1
    fi
done

cd "$host_repo"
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
