# GPUI C3 package

`gpui.c3l` is a C3 source library containing the `gpui` module. The native
host is shipped separately under `native/prebuilt/<platform>/`.

Build the host and assemble the package locally:

```sh
./common/native/build_host.sh
./tools/package.sh
```

Use the package from a clean C3 project:

```json
{
  "dependency-search-paths": [ "../dist" ],
  "dependencies": [ "gpui" ],
  "sources": [ "src/**" ]
}
```

The runtime loads the native host with `dlopen`. Either set:

```sh
GPUI_DOTNET_LIB=/path/to/libgpui_dotnet.dylib
```

or place `libgpui_dotnet.dylib` beside the executable or in
`native/prebuilt/macos-aarch64/` relative to the working directory.

The JSON snippet above is the complete project configuration needed by a
consumer.
