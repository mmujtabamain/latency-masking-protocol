# Architecture

The project is a C3 application with a C3 GPUI binding backed by the pinned
GPUI.NET native host. All UI construction happens in C3; the Rust host performs
snapshot validation, GPUI element materialization, layout, text shaping,
painting, and platform windowing.

## Layers

```
src/main.c3                     application
bindings/gpui/include.c3        public module entry (`import gpui;`)
bindings/gpui/api/              fluent Element API
bindings/gpui/protocol/         render arena encoder
bindings/gpui/runtime/          application, window, callbacks, lifetime
bindings/gpui/abi/              exact native contract and host loader
vendor/gpui-dotnet/             pinned upstream host (not modified)
native/prebuilt/                patched release dylib produced by build_host.sh
```

The public API is a compact value handle:

```c3
struct Element
{
    uint id;
    uint generation;
}
```

Handles are transient: they refer to nodes in the current render arena and are
rejected when the arena generation changes. This keeps the fluent API allocation
free while still catching use outside a render callback.

## Render lifecycle

1. The application calls `gpui::run(options)`.
2. The runtime loads the native host, validates the ABI version and schema hash,
   and installs all 15 callback slots.
3. `application_started` enqueues an `Open` application command. The native host
   opens the window and invokes `window_opened`.
4. The native host calls `render(session_id, arena, root, revision)`.
5. The runtime calls `protocol::begin()`, invokes the application render
   function, and finalizes the arena descriptor.
6. The runtime calls the host's `validate_render` locally. A failure is returned
   immediately with the host status.
7. The host decodes the arena, materializes GPUI elements, and calls
   `render_completed(session_id, revision, status)` exactly once.

The arena buffers are owned by C3 and reused across frames. The native host only
borrows them for the duration of the render callback. `protocol::dispose()`
releases them when the application exits.

## Arena invariants

- Node zero is normally the root for the acceptance example, but any node may be
  the root as long as it has no parent.
- Every non-root node must be reachable from the root exactly once.
- Child edges are stored in submission order.
- Float values are bit-reinterpreted into the low 32 bits of `a`; `b` is zero.
- `F32x2` packs two floats into `a`.
- `Data` operations store byte offsets into the UTF-8 arena in `a` and lengths in
  `b`.
- `RenderArena.flags` and all `required_*_capacity` fields are zero.

## Threading

`run_application` owns the main thread and runs the platform event loop. The
render and lifecycle callbacks run on the host's thread. `notify()` calls
`notify_view` and must not be treated as a general-purpose cross-thread channel
without additional synchronization.

## Error handling

The native host returns negative status codes for ABI, validation, and lifecycle
failures. The runtime surfaces local validation failures through
`render_completed`'s status and logs them to stderr. `GPUI_TRACE=1` enables
per-frame diagnostics without changing behavior.
