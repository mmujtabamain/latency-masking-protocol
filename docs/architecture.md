# Architecture

The project is a C3 application with a C3 GPUI binding backed by the pinned
GPUI.NET native host. All UI construction happens in C3; the Rust host performs
snapshot validation, GPUI element materialization, layout, text shaping,
painting, and platform windowing.

## Layers

```
protocol/src/                            transport-independent LMP implementation
examples/netplay/src/game/               ENet session adapter, prediction and replay
examples/netplay/src/bot/                scripted clients
tools/scale/                             in-memory discovery benchmarks
examples/netplay/src/shared/             binary ENet payloads and shared movement rules
examples/netplay/src/server/             authoritative world, ENet service loop, server window
examples/netplay/src/client/             connect form, network worker, client window
common/bindings/enet/                    C3 host API, native bridge and platform configuration
common/vendor/enet/                      pinned ENet source and headers
common/bindings/gpui/include.c3          public module entry (`import gpui;`)
common/bindings/gpui/api/                fluent Element API
common/bindings/gpui/protocol/           render arena encoder
common/bindings/gpui/runtime/            application, window, callbacks, lifetime
common/bindings/gpui/abi/                exact native contract and host loader
common/vendor/gpui-dotnet/               pinned upstream host (not modified)
common/native/prebuilt/                  patched release dylib produced by build_host.sh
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
render and lifecycle callbacks run on the host's thread.

Each ENet host belongs to a single thread. The server services all peers and
advances movement at 60 Hz in the same loop. Every second tick publishes a full snapshot. Headless mode
runs that loop on the main thread. Windowed mode runs it on a worker and
publishes a copy of the world under a mutex for the map. Rendering never
advances the simulation.

The client network worker receives independent snapshots and transmits ready
movement without waiting for the previous acknowledgement. The same worker samples input and runs local prediction at 60 Hz. Remote
players interpolate between buffered snapshots by server tick and player ID. A mutex protects client state
and the pending movement queue. Shutdown joins the worker before ENet cleanup.

## Error handling

The native host returns negative status codes for ABI, validation, and lifecycle
failures. The runtime surfaces local validation failures through
`render_completed`'s status and logs them to stderr. `GPUI_TRACE=1` enables
per-frame diagnostics without changing behavior.

## Multiple windows

`gpui::run` registers the initial window, and `gpui::open_window` adds another
window with its own render function. `AppOptions.has_position` with `left` and
`top` asks the native host to open a window at an explicit logical-pixel
position instead of centering it; the client and server expose this through
`--window <x> <y> <width> <height>`. The runtime keeps a fixed registry of up
to 16 windows, assigns monotonically increasing IDs, dispatches native `Open`
and `Close` commands, and looks up the render function by session ID.

`gpui::notify()` targets the active window. `gpui::notify_window(id)` targets a
specific window. Closing the active window selects another open window when one
remains.

The callback registry is currently global across windows. Events are dispatched
against the most recently committed callback set, so applications that render
multiple windows with interactive controls should avoid relying on
cross-window callback ordering until the registry is split per window.

## Components

`common/bindings/gpui/components/` contains ordinary C3 functions:

- `button(label)` creates a native Button with a text child.
- `input(key)` creates a retained Input resource with key, initial value, and
  placeholder fields; `on_change` and `on_submit` bind control events.
- `focus_target(key)` makes a Div focusable; `focus(key)` and `blur(key)`
  dispatch focus commands.
- `on_key_down(cb)` and `on_key_up(cb)` bind keyboard observers; the callback
  receives the normalized key name, modifiers, and repeat state.
- `left`, `top`, `right`, and `bottom` set absolute offsets in pixels.
- `scroll(key)` creates a retained Scroll resource; `scroll_x`, `scroll_y`,
  `scroll_both`, scrollbar, and scroll command helpers are available.
- `list(key, item_count, item_renderer)` registers a virtualized list renderer.
  The host requests item batches through `list_render_range`, and each batch is
  submitted as a normal render arena with a nonzero artifact ID.
- `image(source)` creates a native Image node with object-fit and grayscale
  operations.

These are not a widget framework. They are reusable builders returning
`gpui::Element`.

## Text and fonts

The host is built with GPUI's `font-kit` feature and embeds
`common/assets/fonts/Inter-Regular.ttf`. Inter is registered before the first window
and set as the default family. Without `font-kit`, GPUI uses `NoopTextSystem`,
which lays out text but rasterizes no glyphs.

## Known limitations

- Per-window callback registries are not implemented; the callback set is
  global.
- Virtualized lists are supported. Item callbacks are not yet registered
  independently per batch, so list items should not rely on `.on_click` or
  `.on_change` until the artifact callback registry is split.
- Virtualized tables are not exposed yet.
- Text input is uncontrolled after creation; use `set_input_value` for explicit
  writes. Focus/selection/IME are retained by the host keyed on the input key.
- Accessibility is delegated to the host and has not been independently tested.
- Only macOS ARM64 has been built and run. Linux and Windows support is
  untested.
- Visual checks are manual, using `winshot` or the harness capture script. No
  automated pixel-diff suite is included.
