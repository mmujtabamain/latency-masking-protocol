#!/bin/sh

set -eu

project_root=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
c3_dir="$project_root/common/c3"

resolve_archive_info() {
    os_name=$(uname -s)
    case "$os_name" in
        Darwin)
            archive_name=c3-macos.zip
            download_url=https://github.com/c3lang/c3c/releases/latest/download/c3-macos.zip
            ;;
        Linux)
            archive_name=c3-linux-static.tar.gz
            download_url=https://github.com/c3lang/c3c/releases/latest/download/c3-linux-static.tar.gz
            ;;
        *)
            echo "Unsupported OS for automatic C3 download: $os_name" >&2
            exit 1
            ;;
    esac
}

resolve_c3_ls_archive_info() {
    os_name=$(uname -s)
    arch_name=$(uname -m)
    case "$os_name-$arch_name" in
        Darwin-arm64)
            archive_name=c3_ls-macos-aarch64.tar.gz
            download_url=https://github.com/ManuLinares/c3_ls/releases/latest/download/c3_ls-macos-aarch64.tar.gz
            ;;
        Darwin-x86_64)
            archive_name=c3_ls-macos-x86_64.tar.gz
            download_url=https://github.com/ManuLinares/c3_ls/releases/latest/download/c3_ls-macos-x86_64.tar.gz
            ;;
        Linux-x86_64)
            archive_name=c3_ls-linux-x86_64.tar.gz
            download_url=https://github.com/ManuLinares/c3_ls/releases/latest/download/c3_ls-linux-x86_64.tar.gz
            ;;
        Linux-aarch64)
            archive_name=c3_ls-linux-aarch64.tar.gz
            download_url=https://github.com/ManuLinares/c3_ls/releases/latest/download/c3_ls-linux-aarch64.tar.gz
            ;;
        *)
            echo "Unsupported OS/architecture for automatic c3_ls download: $os_name $arch_name" >&2
            exit 1
            ;;
    esac
}

extract_archive() {
    archive_file=$1
    staging_dir="$project_root/.c3.tmp"
    rm -rf "$staging_dir"
    mkdir -p "$staging_dir"

    case "$archive_file" in
        *.zip)
            if command -v unzip >/dev/null 2>&1; then
                unzip -q "$archive_file" -d "$staging_dir"
            elif command -v tar >/dev/null 2>&1; then
                tar -xf "$archive_file" -C "$staging_dir"
            else
                echo "Error: unzip or tar is required to extract $archive_file." >&2
                rm -rf "$staging_dir"
                exit 1
            fi
            ;;
        *.tar.gz)
            tar -xzf "$archive_file" -C "$staging_dir"
            ;;
        *)
            echo "Unsupported archive format: $archive_file" >&2
            rm -rf "$staging_dir"
            exit 1
            ;;
    esac

    # Archives unpack under a single top-level directory (e.g., c3/); flatten into common/c3/.
    source_dir="$staging_dir"
    if [ -d "$staging_dir/c3" ]; then
        source_dir="$staging_dir/c3"
    else
        single_dir=
        entry_count=0
        for entry in "$staging_dir"/*; do
            [ -e "$entry" ] || continue
            entry_count=$((entry_count + 1))
            [ -d "$entry" ] && single_dir="$entry"
        done
        if [ "$entry_count" -eq 1 ] && [ -n "$single_dir" ]; then
            source_dir="$single_dir"
        fi
    fi

    saved_c3_ls=
    if [ -f "$c3_dir/c3_ls" ]; then
        saved_c3_ls="$project_root/.c3_ls.preserve"
        cp "$c3_dir/c3_ls" "$saved_c3_ls"
    fi

    rm -rf "$c3_dir"
    mkdir -p "$c3_dir"
    cp -a "$source_dir"/. "$c3_dir"/
    rm -rf "$staging_dir"

    if [ -n "$saved_c3_ls" ]; then
        mv "$saved_c3_ls" "$c3_dir/c3_ls"
        chmod +x "$c3_dir/c3_ls"
    fi

    for binary in c3c c3fmt; do
        if [ -f "$c3_dir/$binary" ]; then
            chmod +x "$c3_dir/$binary"
        fi
    done
}

check_quarantine() {
    tool_path=$1
    if [ "$(uname -s)" = "Darwin" ] && command -v xattr >/dev/null 2>&1; then
        if xattr -p com.apple.quarantine "$tool_path" >/dev/null 2>&1; then
            echo "Error: $tool_path is quarantined by macOS Gatekeeper." >&2
            echo "Run: xattr -d com.apple.quarantine \"$tool_path\"" >&2
            exit 1
        fi
    fi
}

ensure_tool() {
    tool_name=$1
    tool_path="$c3_dir/$tool_name"

    if [ ! -x "$tool_path" ]; then
        resolve_archive_info
        archive_path="$project_root/$archive_name"
        downloaded_archive=0

        if [ ! -f "$archive_path" ]; then
            if ! command -v curl >/dev/null 2>&1; then
                echo "Error: curl is required to download $download_url." >&2
                exit 1
            fi
            echo "Downloading $tool_name toolchain from $download_url..." >&2
            curl -fsSL -o "$archive_path.tmp" "$download_url"
            mv "$archive_path.tmp" "$archive_path"
            downloaded_archive=1
        fi

        extract_archive "$archive_path"
        if [ "$downloaded_archive" -eq 1 ]; then
            rm -f "$archive_path"
        fi

        if [ ! -x "$tool_path" ]; then
            echo "Error: $tool_name was not found in $c3_dir after extraction." >&2
            exit 1
        fi
    fi

    check_quarantine "$tool_path"
}

ensure_c3_ls() {
    tool_path="$c3_dir/c3_ls"

    if [ -x "$tool_path" ]; then
        check_quarantine "$tool_path"
        return
    fi

    resolve_c3_ls_archive_info
    archive_path="$project_root/$archive_name"
    downloaded_archive=0

    if [ ! -f "$archive_path" ]; then
        if ! command -v curl >/dev/null 2>&1; then
            echo "Error: curl is required to download $download_url." >&2
            exit 1
        fi
        echo "Downloading c3_ls from $download_url..." >&2
        curl -fsSL -o "$archive_path.tmp" "$download_url"
        mv "$archive_path.tmp" "$archive_path"
        downloaded_archive=1
    fi

    staging_dir="$project_root/.c3.tmp"
    rm -rf "$staging_dir"
    mkdir -p "$staging_dir"
    tar -xzf "$archive_path" -C "$staging_dir"

    binary_path=$(find "$staging_dir" -type f -name c3_ls | head -n 1)
    if [ -z "$binary_path" ]; then
        echo "Error: c3_ls was not found in $archive_name." >&2
        rm -rf "$staging_dir"
        exit 1
    fi

    mkdir -p "$c3_dir"
    cp "$binary_path" "$tool_path"
    chmod +x "$tool_path"
    rm -rf "$staging_dir"

    if [ "$downloaded_archive" -eq 1 ]; then
        rm -f "$archive_path"
    fi

    check_quarantine "$tool_path"
}

clean_toolchain() {
    rm -rf "$c3_dir" "$project_root/.c3.tmp" "$project_root/.c3_ls.preserve" "$project_root/build"
    rm -f \
        "$project_root/c3-macos.zip" \
        "$project_root/c3-macos.zip.tmp" \
        "$project_root/c3-linux-static.tar.gz" \
        "$project_root/c3-linux-static.tar.gz.tmp" \
        "$project_root/c3-windows.zip" \
        "$project_root/c3-windows.zip.tmp" \
        "$project_root/c3_ls-macos-aarch64.tar.gz" \
        "$project_root/c3_ls-macos-aarch64.tar.gz.tmp" \
        "$project_root/c3_ls-macos-x86_64.tar.gz" \
        "$project_root/c3_ls-macos-x86_64.tar.gz.tmp" \
        "$project_root/c3_ls-linux-x86_64.tar.gz" \
        "$project_root/c3_ls-linux-x86_64.tar.gz.tmp" \
        "$project_root/c3_ls-linux-aarch64.tar.gz" \
        "$project_root/c3_ls-linux-aarch64.tar.gz.tmp"
}

action=${1-}
case "$action" in
    ensure)
        tool_name=${2-}
        case "$tool_name" in
            c3c|c3fmt) ensure_tool "$tool_name" ;;
            c3_ls) ensure_c3_ls ;;
            *) echo "Usage: $0 ensure <c3c|c3fmt|c3_ls>" >&2; exit 1 ;;
        esac
        ;;
    clean)
        clean_toolchain
        ;;
    *)
        echo "Usage: $0 <ensure <c3c|c3fmt|c3_ls>|clean>" >&2
        exit 1
        ;;
esac
