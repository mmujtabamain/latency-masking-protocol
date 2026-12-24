#!/bin/sh

set -eu

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
host_repo="$root/vendor/gpui-dotnet"
host_commit=d27731929f559a2524e8cd8dad7b0a98ad983641
host_manifest=crates/gpui-dotnet/hosts/default/Cargo.toml
host_os=$(uname -s)
host_arch=$(uname -m)

case "$host_os:$host_arch" in
    Darwin:arm64)
        platform=macos-aarch64
        library=libgpui_dotnet.dylib
        ;;
    Linux:x86_64)
        platform=linux-x86_64
        library=libgpui_dotnet.so
        ;;
    MINGW*:x86_64|MSYS*:x86_64)
        platform=windows-x86_64
        library=gpui_dotnet.dll
        ;;
    *)
        echo "error: unsupported GPUI host platform: $host_os $host_arch" >&2
        exit 1
        ;;
esac

built_library="$host_repo/crates/gpui-dotnet/target/release/$library"
destination="$root/native/prebuilt/$platform/$library"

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
if [ "$platform" = windows-x86_64 ]; then
    pwsh -NoProfile -File eng/build-native.ps1 -ManifestPath "$host_manifest" -Configuration release
else
    sh eng/build-native.sh "$host_manifest" release
fi

mkdir -p "$(dirname -- "$destination")"

if [ "$host_os" = Darwin ]; then
    # ld-27106 can emit an unaligned LC_SYMTAB string pool, which dyld rejects.
    codesign --remove-signature "$built_library"
    python3 "$root/../tools/patch_macho.py" "$built_library" "$built_library"
    codesign --force --sign - "$built_library"
fi

cp "$built_library" "$destination"

echo "built $destination"
