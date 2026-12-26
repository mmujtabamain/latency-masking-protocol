# Architecture

The project has two layers of C3 code. The LMP layer is a sans-I/O protocol core
(`protocol/src`, `lmp`) with two consumers: the standalone ENet movement example
(`examples/netplay`) and the Fabric Minecraft integration (`examples/mc-mod`), which reaches
the core through a flat C ABI and JNI bridge (`protocol/ffi`). The netplay UI is a C3 GPUI
application backed by the pinned GPUI.NET native host; all UI construction happens in C3,
while the Rust host performs snapshot validation, GPUI element materialization, layout, text
shaping, painting, and platform windowing.

## Layers

```
protocol/src/                            transport-independent LMP core and profiles
  types.c3, codec.c3                     wire v4 constants, envelope, record schemas/channels
  elements.c3, digest.c3                 element receiver (coverage/window/events), SHA-256 digest
  membership.c3, outbox.c3               dense group index with generations; bounded outbox
  client.c3, server.c3                   ClientCore and ServerCore state machines
  direct.c3                              direct-preview profile mechanics in core
  link.c3                                shared client peer-link handshake, probes, RTT
  full/                                  full discovery profile (server sampling/admission,
                                         client candidates/probes, adaptive selection)
  sim.c3                                 deterministic in-memory network for tests and scale
protocol/test/                           core, profile, fixture and scale tests
protocol/ffi/                            flat C ABI v3 (lmp_abi.h, lmp_ffi.c3), JNI shim, native build
tools/spec/vectors.c3                    codec conformance vector generator
examples/netplay/                        standalone ENet movement example and evaluation harness
  src/game/                              Session ENet adapter, PreviewStore consumer store, RemoteView
  src/server/, src/client/, src/bot/     agent/server loops, UI, scripted headless client
  src/shared/                            binary input/snapshot payloads and shared movement rules
examples/mc-mod/                         Fabric Minecraft mod consumer (Java) over FFI ABI v3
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

`common/`, `tools/` and the platform run scripts support the netplay example in this combined
tree; the protocol core and `protocol/ffi` are independent of ENet, GPUI and the example.
`examples/netplay` carries its own project, run scripts and README when split out.

## LMP core

The core is a set of plain C3 modules with no sockets, OS clock reads, file I/O, GUI or
application payload semantics. Callers pass the current monotonic time in microseconds, feed
received bytes per channel, drain an outbox of encoded `(conn, channel, bytes)` records, and
receive consumer events through a callback (or polled queue over the FFI). Protocol state lives
in the core handle and in the profile object attached to it; nothing is global.

- **Codec and types.** `types.c3` holds version 4 constants (`VERSION` 0x4c4d5004,
  `PEER_VERSION` 0x4c4d5084), channel numbers and delivery classes, element stream constants
  and limits, statuses and `Config` defaults. `codec.c3` owns the envelope, the fixed record
  type table with its schema letters and per-type channel, big-endian encoding/decoding and
  strict rejection of malformed records.
- **Server core (`ServerCore`).** Sessions, membership index and generations, registered
  element streams, per-stream publisher coverage and submission-digest ledger, grants and
  leases, transfers, timings, introduction and probe bookkeeping, optional relay and pause.
  The server consumer plugs in through `ServerApp` (`submit` notification and optional
  `authorize` callback) or the profile hooks. The core validates every `SUBMIT`, stores only
  the digest (not the element body) of the submitted element, notifies the consumer, verifies
  that an accepted `VERDICT` digest equals the SHA-256 of the submitted element, and relays
  verdicts and coverage. It never simulates gameplay or computes previews.
- **Client core (`ClientCore`).** Subscriptions and publication groups, stream registration
  from `STREAM`, `publish` (validates, queues `SUBMIT` upstream first, then sends `PREVIEW` on
  each matching outgoing grant) and `preview_element` (explicit sequence, no submission),
  grant and lease tracking, preview authorization, relay intake, peer-link adapters and the
  consumer event stream. Each element stream owns an `ElementRx` receiver that keeps one
  coverage watermark, a 256-sequence arrival-timestamp ring for late/duplicate/window
  filtering and lead diagnostics, and never stores element bodies, deadlines, settlement or
  rollback state.
- **Profiles.** `protocol/src/full/` is the full discovery policy: server sampling of bounded
  candidates, paired introductions and directional admission (`ADMIT_ASK`/`OFFER`/`REPLY`);
  client candidate table, cooldowns, probing and admission requests; adaptive selection with
  saving estimates, hysteresis, replacement and `REPORT`. `direct.c3` is the direct-preview
  profile used by Minecraft: direct HELLO/mode handling, interest memberships keyed by the
  publisher session, introductions and probe measurement stored for the consumer, direct
  grants, relay and pause. Both profiles share the core records, element streams, verdicts,
  coverage and authorization checks. `lmp_full` is linked only into the netplay example and
  tests, never into the FFI library.
- **Tests and simulation.** `sim.c3` is a seeded in-memory datagram network with delay,
  jitter, loss, duplication and reliable per-channel ordering. `protocol/test/` covers codec
  round-trips and rejections, receiver coverage/window/discard behavior, client `/` server
  validation of submissions, verdicts, relay and coverage, the direct profile, the fixture
  workload and full discovery/scale. `tools/test_protocol.sh` runs them without ENet or GPUI.

## Consumer-owned reconciliation boundary

The protocol core deliberately stops at validated, authorized events. It emits `PREVIEW` (fresh
direct or relayed element), `VERDICT` (accepted digest or empty rejection), `COVERAGE`
(monotonic watermark), `DISCARD` (drop provisional state for a publisher/stream) and
`GRANT`/`REVOKE` (route changes, with transfer flags), and nothing else. It never applies a
preview to application state, sets a deadline, decides expiry, or rolls anything back.

Each consumer owns the provisional model and reconciliation:

- **Netplay example (`examples/netplay`).** Movement is element stream 1 with fixed 1-byte
  elements (direction codes per input sequence) sent on the example's own unreliable input
  channel. `Session` calls `ClientCore.preview_element` for sampled directions on outgoing
  grants; the server calls `ServerCore.relay` in relay mode and `ServerCore.coverage` after
  applying inputs; snapshots carry per-player checkpoint coverage. `game/PreviewStore` keeps
  pending direction codes above coverage with a 4.5-second TTL and duplicate/late filtering;
  `game/RemoteView` replays the contiguous run over the latest authoritative snapshot base and
  smooths corrections. No per-operation verdicts are used on the movement stream.
- **Minecraft mod (`examples/mc-mod`).** Capture is read-only and produces immutable element
  observations; the client calls `ClientCore.publish`, so the core queues `SUBMIT` upstream
  and sends `PREVIEW` to granted subscribers. `ServerPreviewValidator` checks each polled
  submission against the actual vanilla outcome (movement pose, loaded block state, shift
  state, swing outcome, living flags and hand stacks) and `LmpServerSession` answers with a
  SHA-256 digest verdict, emits per-stream coverage at tick end, derives tracking interest and
  runs adaptive saving-based admission. `PreviewPolicy` + `PacketReconciler` keep pending
  entries keyed by (publisher player, stream, sequence): an accepted digest matching the
  entry's bytes confirms it without reapplying, while rejection or a mismatching accepted
  digest, 8-second expiry, `DISCARD` or resets restore only the fields that entry still owns.
  `COVERAGE` advances a per-stream watermark that filters late previews. Vanilla updates
  maintain the confirmed values independently; teleports supersede movement hints.

## Flat C ABI (v3)

`protocol/ffi/lmp_abi.h` is the C contract (`LMP_ABI_VERSION 3`); `lmp_ffi.c3` implements it
over the core direct-preview profile and `lmp_jni.c` binds it for Java. Handles are opaque
pointers with magic validation; every call checks pointers, buffer capacities, lengths, enums
and handle magic before touching the core. The wrapper owns bounded queues for client events
(`LMP_EVENT_META_WORDS` 12 words, 256-byte payload capacity) and validated server submissions
(`LMP_SUBMISSION_META_WORDS` 5 words, 256-byte payload capacity) so no callbacks enter the
embedding runtime. Client calls cover create/destroy, start, set mode, set RTT, service,
receive, peer opened/closed, dial/hangup polling, outbox and event polling, state, `publish`,
`preview`, player/session mapping, streams, grants, links, publisher info and recent lead.
Server calls cover create/destroy, connect/disconnect, receive, interest, introduce, grant,
revoke, renew, move publication, coverage, relay, submission polling, verdict, timing,
relay/pause toggles, service, outbox polling, state, metrics and session/grant/member/group/
measurement queries. Server create registers the Minecraft streams 1, 3 and 4 with their fixed
element sizes and 3-element payload bounds. All calls are owner-thread only; the C ABI makes
no thread-safety promise.

## Examples and threading

**Netplay example.** The ENet thread owns the `Session`, upstream and peer ENet hosts,
`ClientCore` and `PreviewStore`; it services upstream events before peer events and bounds
peer work per iteration. `RemoteView` reads the latest snapshot and preview store on the same
thread. The GUI/rendering thread reads copied world, display and diagnostics under a mutex.
The server services all peers, advances the 60 Hz world, publishes snapshots at 30 Hz, relays
inputs in relay mode, calls core coverage and captures the server-window snapshot under its
mutex; rendering never advances the simulation. The headless bot shares the client session
and display model without GPUI.

**Minecraft mod.** The client owner thread (client tick/send path) owns `CoreClient`,
`LmpClientSession`, `PreviewPolicy` and `PacketReconciler`; vanilla network Netty threads only
frame peer-link bytes into a bounded owner-thread inbox, and capture produces immutable
snapshots/observations delivered on the owner thread. The server owner thread owns
`CoreServer`, `LmpServerSession`, `ServerPreviewValidator` and coverage/verdict handling; the
typed play payload receiver enqueues inbound LMP records for the server thread, and Netty
threads never call the native core. Both sides call FFI handles only on their owner thread.
The server-side LMP core is matchmaker and authority only: it validates submissions,
relays verdicts/coverage and never simulates gameplay.

## GPUI application layer

The netplay client and server windows are built on a C3 GPUI binding backed by the pinned
GPUI.NET native host. The public API is a compact value handle:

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

No LMP core handle is shared between threads. Each `ClientCore` or `ServerCore`
is owned by one thread (see **Examples and threading** above); transport threads
only hand bytes and events across bounded queues, and FFI/JNI calls happen on the
owning Java thread. In the netplay example each ENet host belongs to a single
thread. The server services all peers and advances movement at 60 Hz in the same
loop; every second tick publishes a full snapshot. Headless mode runs that loop on
the main thread, while windowed mode runs it on a worker and publishes a copy of
the world under a mutex for the map. Rendering never advances the simulation.

The netplay client network worker receives independent snapshots and transmits
ready movement without waiting for the previous acknowledgement. The same worker
samples input and runs local prediction at 60 Hz; remote players interpolate
between buffered snapshots by server tick and player ID, with the consumer-owned
`PreviewStore` replaying pending preview runs above snapshot coverage. A mutex protects
client state and the pending movement queue. Shutdown joins the worker before ENet
cleanup.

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
