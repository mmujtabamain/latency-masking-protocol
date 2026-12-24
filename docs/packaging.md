# Packaging the native host

## Build

The host is built from the pinned vendored revision:

```sh
cd common/vendor/gpui-dotnet
sh eng/build-native.sh crates/gpui-dotnet/hosts/default/Cargo.toml release
```

The output is:

```
common/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.dylib
```

`common/native/build_host.sh` automates the build, copy, patch, and ad-hoc signing:

```sh
./common/native/build_host.sh
```

It writes `common/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib`.

## macOS 27 linker workaround

The platform linker on macOS 27 (`ld-27106.1`, Xcode 21) can emit a dylib whose
`LC_SYMTAB` string pool is not 8-byte aligned. dyld rejects it with:

```
mis-aligned LINKEDIT string pool, fileOffset=0x...
```

The same dylib is produced by a plain `cargo build`; this is a linker output
issue, not a host source issue. `tools/patch_macho.py` inserts zero padding
before the string pool, updates `LC_SYMTAB.stroff` and the `__LINKEDIT` segment
size, and leaves the file ready to sign. `common/native/build_host.sh` then applies an
ad-hoc signature.

`-ld_classic` is ignored on this toolchain, and `rust-lld` cannot read the macOS
27 SDK's TAPI files (`arm64e.x1-macos` architecture entries). Patching the
linker output is the current workaround.

## Runtime loading

The C3 runtime loads the host with `dlopen`/`dlsym` so the application does not
record a machine-specific install name. The search order is:

1. `GPUI_DOTNET_LIB` environment variable
2. `./libgpui_dotnet.dylib`
3. `libgpui_dotnet.dylib`
4. `common/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib`
5. `native/prebuilt/macos-aarch64/libgpui_dotnet.dylib` in a distributed package
6. `common/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.dylib`
7. `../../common/native/prebuilt/macos-aarch64/libgpui_dotnet.dylib`
8. `../../common/vendor/gpui-dotnet/crates/gpui-dotnet/target/release/libgpui_dotnet.dylib`

Entries 6 and 7 are relative to `build/debug/` or `build/release/`, which is the
working directory used by `run.sh`.

Linux follows the same search order with `libgpui_dotnet.so` and the
`linux-x86_64` prebuilt directory. On Windows, the packaged executables load
`gpui_dotnet.dll` from the application directory. On all three platforms,
`GPUI_DOTNET_LIB` can point to a different native host.

## Text rendering

The pinned host does not enable GPUI's `font-kit` feature by default. Without
it, `gpui_macos` constructs `NoopTextSystem`: it lays out text and returns
synthetic advances but rasterizes no glyphs. `common/native/patches/gpui-dotnet-host.patch`
enables the feature, embeds `common/assets/fonts/Inter-Regular.ttf`, registers it
before the first window, and sets Inter as the default font family.
`common/native/build_host.sh` applies the patch idempotently after cloning the pinned
host.

## Repository hygiene

`.gitignore` excludes `build/`, `common/c3/`, `common/vendor/gpui-dotnet/`, `common/native/prebuilt/`, compiled
libraries, and Python caches. The vendored host and the prebuilt dylib are local
build inputs, not tracked source.

## Verification

The acceptance application is built and run with:

```sh
./run.sh server
GPUI_TRACE=1 ./build/debug/server
```

A successful frame logs:

```
gpui: submitted frame 1 (nodes=2, ops=10, children=1, utf8=0).
gpui: render revision 1 accepted.
```

The test suite is:

```sh
common/c3/c3c test
```

`tools/check_abi.sh` regenerates the semantic constants, verifies the generated
file is current, checks formatting, validates operation value kinds against the
pinned schema, and runs the tests.

## Source package

`tools/package.sh` builds `dist/gpui.c3l` from `common/bindings/gpui/**` and copies
the patched host to `dist/native/prebuilt/macos-aarch64/`.

A clean C3 project can depend on the package without referencing `common/bindings/**`:

```json
{
  "dependency-search-paths": [ "../../dist" ],
  "dependencies": [ "gpui" ],
  "sources": [ "src/**" ]
}
```

Set `GPUI_DOTNET_LIB` to the packaged dylib or place it in the loader search
paths. `dist/README.md` shows the minimal project shape.

The host is built with GPUI's `font-kit` feature and embeds
`common/assets/fonts/Inter-Regular.ttf`; the package therefore does not need a
separate font asset at runtime.
