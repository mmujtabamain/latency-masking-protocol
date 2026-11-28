# GPUI for C3 — Implementation Specification

## 1. Objective

Implement an idiomatic C3 GUI library backed by the existing GPUI.NET native Rust host. The public API should resemble native Rust GPUI: fluent, declarative element construction using ordinary C3 functions and methods. Applications should not need to write Rust or C, install .NET, or interact with raw ABI records.

Use [GPUI.NET](https://github.com/akeit0/gpui-dotnet) as the starting point, not a new Rust FFI wrapper around GPUI. Inspect the existing repository and its build instructions before implementing anything. Reuse its existing native functionality, schema, rendering protocol, retained controls and event handling wherever possible. Do not modify the Rust host unless an actual missing capability or correctness issue requires it.

The examples in this specification define the intended C3 API, not an existing library or a verified compilation result. Validate C3 syntax, upstream ABI details and platform behavior during implementation.

## 2. Primary acceptance example

The first milestone must compile and run this application unchanged (including its fluent method chaining and options initializer):

```c
module app;

import gpui;

fn gpui::Element render()
{
    return gpui::div()
        .size_full()
        .flex()
        .items_center()
        .justify_center()
        .bg(0x18181BFF)
        .child(
            gpui::div()
                .size(200, 200)
                .rounded(12)
                .bg(0x3B82F6FF)
        );
}

fn void main()
{
    gpui::run({
        .title = "My Application",
        .width = 800,
        .height = 600,
        .render = &render,
    });
}
```

Expected behavior:

- A native window titled `My Application`, with an initial content size of 800 × 600 logical pixels, subject to the platform's window sizing conventions.
- A dark background (`#18181B`) and a blue (`#3B82F6`) 200 × 200 logical-pixel box with a 12-pixel corner radius.
- The box remains centered when the window is resized.
- The application closes normally and releases its resources.
- GPUI performs layout and rendering. No browser, webview, .NET runtime, independent renderer, or independent layout engine is used.

Do not implement unrelated functionality before making this example work against the actual native host.

## 3. Architecture

```mermaid
flowchart TD
    A[C3 application] --> B[Fluent C3 API]
    B --> C[C3 render arena and runtime]
    C --> D[Generated C ABI bindings]
    D <--> E[Existing GPUI.NET native host]
    E --> F[Native GPUI]
    F --> G[Platform windowing and GPU backend]
    E -->|Events and lifecycle callbacks| C
    C -->|Typed application callbacks| A
```

Separate the implementation into the following logical layers, without imposing a directory structure:

| Layer            | Responsibility                                                                                |
| ---------------- | --------------------------------------------------------------------------------------------- |
| Raw ABI          | Exact native types, function pointers, callbacks, constants and protocol identifiers.         |
| Protocol encoder | Construct and finalize native-compatible render records.                                      |
| Runtime          | Application lifecycle, window mapping, callback dispatch, ownership, errors and invalidation. |
| Public API       | Idiomatic C3 constructors, fluent methods, typed options and handles.                         |
| Components       | Reusable C3 functions and wrappers around native retained controls.                           |

All UI builder calls should execute in C3. Submit a completed render description through the host's existing callback/protocol rather than calling Rust for each property. The Rust host remains responsible for decoding, native GPUI element construction, layout, painting, text shaping and platform integration.

Do not claim zero-copy rendering: the protocol may avoid intermediate serialization and per-property FFI calls, but native validation, decoding and materialization still cost CPU time and may allocate.

## 4. Establish the upstream contract first

Pin GPUI.NET to a specific commit and record its license, ABI version, schema hash, toolchain requirements and native dependencies. Do not target an unpinned `main` branch. Prefer the upstream default native host if it can build independently of .NET. Check its actual crate name, library name, build features and output location rather than assuming previous examples remain valid.

Inspect the [repository](https://github.com/akeit0/gpui-dotnet), particularly its native host, ABI definitions, generated semantic identifiers, schema/generator, render arena validation, snapshot/materialization, application host and C# frontend. The existing C# frontend is a reference implementation for behavior, callback contracts and resource lifetimes; it must not become a runtime dependency.

Before writing a fluent API:

1. Build the pinned native host for macOS ARM64.
2. Verify the exported native API entry point (previously `gpui_dotnet_get_api`) and exact signature.
3. Verify the complete function table layout, callback table, status codes and calling conventions.
4. Verify render arena ownership, lifetime, capacity negotiation, node numbering, root semantics, operation ordering, child ordering, revision rules and any artifact acceptance/release protocol.
5. Verify window creation and shutdown, including which lifecycle callback permits creating a window and which thread must run the event loop.
6. Run a minimal raw C3 smoke test that starts the host, creates a window and submits a valid native render description.

The previously discussed numeric operation codes and ABI version are not authoritative. Derive them from the pinned upstream source. If upstream behavior differs from an example here, preserve the desired public API while correcting its internal implementation.

## 5. Binding generation

Generate the low-level C3 API from authoritative upstream definitions. Prefer extending or consuming GPUI.NET's existing schema/generator. If some ABI declarations are not covered by the schema, investigate `cbindgen` for generating C-compatible headers and translate those headers to C3 using a suitable binding generator. Do not attempt to automatically expose arbitrary Rust traits, generics or private types.

Useful references:

- [GPUI.NET](https://github.com/akeit0/gpui-dotnet)
- [GPUI API](https://docs.rs/gpui/)
- [C3 documentation](https://c3-lang.org/)
- [Rust FFI guide](https://doc.rust-lang.org/nomicon/ffi.html)
- [cbindgen](https://github.com/mozilla/cbindgen)

Generate:

- Exact ABI-compatible structs and function pointer signatures.
- Component identifiers, operation identifiers, value kinds, flags and status codes.
- ABI version and schema hash.
- Primitive fluent style methods where an operation maps mechanically to a typed C3 argument.

Keep generated declarations separate from hand-written runtime and public convenience methods. Commit generated output, make regeneration deterministic, and have CI detect stale output. Consuming applications should not need the generator or Rust compiler when using compatible prebuilt native libraries.

Illustrative generated method (symbolic constants, not hardcoded numeric IDs):

```c
fn Element Element.width(Element self, float value)
{
    return self.op(WIDTH_PX, VALUE_F32, float_bits(value));
}
```

Hand-written composition:

```c
fn Element Element.size(Element self, float width, float height)
{
    return self.width(width).height(height);
}

fn Element Element.center(Element self)
{
    return self.flex().items_center().justify_center();
}
```

Do not generate methods for unsupported component/operation combinations without enforcing their validity. Where necessary, use generator metadata or manually maintained constraints to preserve clear public types and diagnostics.

### ABI validation

Use cross-language layout tests to compare size, alignment and field offsets for every ABI struct, including the entire function and callback tables. Verify exact integer widths, enum representations, pointer sizes, calling conventions and callback return types. Check the ABI version, schema hash and required table size at initialization. Reject incompatible hosts with a useful diagnostic before invoking their function pointers.

Use release-active checks for memory safety and ABI validity; debug-only assertions are not sufficient.

## 6. Element builder

An `Element` is a transient C3 handle to a node in the current render arena, not a pointer to a Rust `Div`. Prefer a compact value type with a node identifier and, if needed for validation, a generation identifier.

```c
struct Element
{
    uint id;
    uint generation;
}
```

Construction allocates a logical node in the active arena. Style methods append typed operation records and return the same handle. Child methods append parent-child relations. No individual heap allocation should be necessary once arena storage has warmed up.

Illustrative implementation:

```c
fn Element div()
{
    return create_node(DIV);
}

fn Element Element.bg(Element self, uint color)
{
    return self.op(BACKGROUND_RGBA, VALUE_U32, color);
}

fn Element Element.child(Element self, Element child)
{
    append_child(self, child);
    return self;
}
```

These internal helper names are proposed. Match the actual upstream encoding of color, floating-point values, node IDs and operation values. In particular, confirm the unit convention for percentages (fraction or 0–100) rather than guessing. Float values encoded as integer fields must be bit-reinterpreted, not numerically cast.

### Render arena

Maintain reusable contiguous buffers for the upstream protocol's node records, operation records, child records and UTF-8 data, plus any additional buffers required by the pinned ABI. Start with a checked, fixed-capacity arena only if useful for the smoke test; move to allocator-backed growing buffers before general use.

```mermaid
sequenceDiagram
    participant R as GPUI.NET host
    participant C as C3 runtime
    participant A as Application
    R->>C: Request render
    C->>C: Begin arena and revision
    C->>A: render()
    A->>C: Build nodes, styles and children
    A-->>C: Root Element
    C->>C: Finalize and validate records
    C-->>R: Arena pointers, lengths and root
    R->>R: Validate, decode and materialize
    R->>R: Layout and paint
```

The protocol may require records to be grouped by node, ranges to be populated, or nodes/children to be ordered. Do not assume fluent call order automatically meets these requirements, particularly for nested children or styling a parent after constructing its descendants. Add a finalization pass only as required by the actual contract.

Check for invalid handles, stale generations, cycles, invalid roots, duplicate parents where prohibited, integer overflow, invalid lengths and buffer overflows. Specify how unreachable nodes and repeated style operations are handled. Preserve child order and style precedence according to the host's semantics.

### Ownership and lifetime

- C3 owns its application state, render buffers and callback registry.
- Rust owns native GPUI objects, windows, rendering and retained native resources.
- Copy temporary text into render-owned UTF-8 storage as necessary; do not retain pointers into temporary C3 strings.
- Do not resize, free or overwrite memory while Rust may still access it.
- Reuse buffers only when the upstream ownership/completion contract permits it; use per-window or per-in-flight-render storage where required.
- Never free foreign allocations with the wrong allocator.
- Do not expose borrowed native pointers beyond their documented lifetimes.
- Validate generations and arena identity before accepting a handle; if the runtime supports multiple arenas, prevent cross-arena handle misuse.

## 7. Public styling API

Use the Rust GPUI naming style where it fits C3. Expose explicit units and predictable method chaining. Choose `0xRRGGBBAA` for public colors and translate to the native representation internally if needed. Interpret pixel dimensions as logical pixels, not physical display pixels.

```c
gpui::div()
    .size(320, 180)
    .min_width(160)
    .max_width(640)
    .padding(16)
    .gap(8)
    .rounded(12)
    .bg(0x27272AFF)
    .border(1)
    .border_color(0x3F3F46FF);
```

```c
gpui::div()
    .size_full()
    .flex()
    .flex_col()
    .items_center()
    .justify_between();
```

```c
gpui::div()
    .width_percent(50)
    .height_full()
    .margin(12)
    .padding_x(24);
```

Cover sizing, flexbox, alignment, spacing, positioning, colors, borders, corner radii, shadows, overflow and typography as available in the host. Do not promise CSS features, grid, animation or other capabilities before confirming upstream support.

Provide a multiple-children convenience method accepting an appropriate C3 slice or variadic interface, in addition to `.child()`:

```c
gpui::div()
    .flex()
    .flex_col()
    .gap(12)
    .children({
        gpui::text("Settings"),
        gpui::text("Appearance"),
        gpui::text("Account"),
    });
```

Implement text with correct UTF-8 encoding, length units, font properties and lifetime management. Expose raw ABI access explicitly for advanced use, without forcing ordinary applications to depend on native protocol identifiers.

## 8. Reusable styles and components

Components should initially be ordinary C3 functions returning `gpui::Element`. Do not introduce a custom markup language, component compiler, virtual DOM or mandatory design system.

```c
fn gpui::Element card_style(gpui::Element element)
{
    return element
        .bg(0x27272AFF)
        .rounded(12)
        .padding(16)
        .border(1)
        .border_color(0x3F3F46FF);
}

fn gpui::Element card(String title, String description)
{
    return gpui::div()
        .style(&card_style)
        .flex()
        .flex_col()
        .gap(8)
        .children({
            gpui::text(title).text_size(20),
            gpui::text(description)
                .text_size(14)
                .text_color(0xA1A1AAFF),
        });
}

fn gpui::Element render()
{
    return gpui::div()
        .size_full()
        .flex()
        .gap(16)
        .padding(24)
        .bg(0x18181BFF)
        .children({
            card("Projects", "12 active projects"),
            card("Deployments", "All systems operational"),
            card("Agents", "3 active agents"),
        });
}
```

Support application-defined theme tokens with ordinary constants and typed structures. Keep design decisions outside the binding core.

## 9. Application lifecycle, state and events

`gpui::run(AppOptions)` initializes and validates the native API, registers the required callbacks, starts the native event loop and creates the initial window. Handle platform UI-thread requirements. Ensure initialization failures and native status codes are not silently swallowed. Define a consistent error policy suitable for C3 while preserving the simple success-path API in the primary example.

Begin with one application and one window. Do not hardcode assumptions about the host's window and view identifiers. Later support multiple windows, each with its own state, render callback, arena and event registry as required by the protocol.

Use explicit state updates and render invalidation at first. Avoid automatic reactivity until there is a demonstrated need.

### Counter acceptance example

```c
module app;

import gpui;

int count = 0;

fn void increment()
{
    count++;
    gpui::notify();
}

fn gpui::Element render()
{
    return gpui::div()
        .size_full()
        .flex()
        .flex_col()
        .items_center()
        .justify_center()
        .gap(16)
        .bg(0x18181BFF)
        .children({
            gpui::textf("Count: %d", count)
                .text_size(32)
                .text_color(0xFFFFFFFF),
            gpui::div()
                .padding(12)
                .rounded(8)
                .bg(0x3B82F6FF)
                .on_click(&increment)
                .child(gpui::text("Increment")),
        });
}

fn void main()
{
    gpui::run({
        .title = "Counter",
        .width = 640,
        .height = 480,
        .render = &render,
    });
}
```

This example exercises pointer events and explicit invalidation. For a production accessible button, prefer a native semantic button wrapper with keyboard activation and focus behavior rather than relying solely on a clickable div.

### Event registry

Use callback identifiers and context pointers compatible with the native event protocol. Expose typed callbacks to C3 users, register them while building the render description and dispatch incoming events through the correct view, revision and callback identity.

```mermaid
flowchart LR
    A[Native input event] --> B[C3 event dispatcher]
    B --> C[Application callback]
    C --> D[State mutation]
    D --> E[notify]
    E --> F[Dirty render]
```

Implement mouse clicks first, then supported mouse, keyboard, hover, focus, scroll and control-change events. Define context ownership and callback disposal. Account for reentrancy, callbacks from removed elements, stale revisions and accepted/rejected render artifacts. Never dispatch a stale callback ID to a newer element merely because the ID has been reused. Do not rebuild application UI for clean native repaints unless the host requires it.

## 10. Retained controls

Render elements are transient. Stateful controls need stable logical identity across rebuilds. Reuse the host's existing resource/controller mechanism rather than creating an independent text editor, scrolling engine or focus system.

Example target API:

```c
fn void username_changed(String value)
{
    // Copy into application-owned storage if retained after the callback.
}

fn gpui::Element render()
{
    return gpui::div()
        .size_full()
        .flex()
        .flex_col()
        .gap(12)
        .padding(24)
        .children({
            gpui::text("Username"),
            gpui::input("username")
                .placeholder("Enter username")
                .on_change(&username_changed),
        });
}
```

Keys must be scoped to the appropriate view/component instance and mapped to native resource IDs. Specify controlled versus uncontrolled state, callback text lifetime, cleanup when controls disappear, and preservation of focus, selection, caret, IME composition and scroll state across renders.

Prioritize text input, scrolling, images, virtualized lists, buttons and focus; then expose other controls supported by the pinned host. Provide custom rendering or native extensions only when a real API gap is established. Do not claim full accessibility until keyboard navigation, semantic roles, screen reader behavior and platform support are tested.

## 11. Performance requirements

- Amortized O(1) append operations for node/style/child construction, where the protocol allows.
- No per-element heap allocation in the C3 builder after warm-up, for simple elements.
- A constant number of FFI crossings for submitting a render arena, independent of the number of style operations (excluding additional native resource or event calls where required).
- Contiguous, reusable buffers; no JSON or string parsing for numeric styles.
- No unnecessary copies or allocations; respect ownership and native decoding requirements.
- Preserve native GPUI layout/rendering and separate application invalidation from platform repainting where supported.

Benchmark, rather than assume, performance parity with native GPUI:

| Workload                      | Measurements                                                                    |
| ----------------------------- | ------------------------------------------------------------------------------- |
| Empty window                  | Startup, RSS, executable and library size                                       |
| 100 / 1,000 / 10,000 elements | C3 construction, finalization, host decoding/materialization, total render time |
| Repeated updates              | Allocation count, buffer growth, memory stability                               |
| Animation or frequent updates | Frame time distribution and missed frames                                       |
| Virtualized scrolling         | Scroll latency and frame times                                                  |
| Text input                    | Input-to-visible-update latency and resource stability                          |

Compare equivalent native Rust GPUI, GPUI.NET and C3 applications on the same hardware, GPUI revision, optimization settings and workloads where practical. Report median and tail latency separately. Do not report hypothetical nanosecond estimates as measured results.

## 12. Testing and distribution

### Testing

- ABI tests: verify all sizes, alignments, offsets, callbacks, version/hash rejection and status handling.
- Encoder tests: verify every generated operation, color and float representation, percentages, node/child ordering and UTF-8 ranges.
- Safety tests: invalid IDs, stale handles, cycles, duplicate keys, overflow, capacity growth and invalid native status results.
- Integration tests: native centered box, resize, clean shutdown, counter updates, keyboard focus, input/IME, multiple windows and retained resource cleanup.
- Visual tests: compare rendered geometry or screenshots using supported native test infrastructure; allow for platform-specific rasterization differences.
- Performance tests: establish repeatable baselines and check regressions.

Test optimized builds, not only debug builds. Use native sanitizers or diagnostic tooling where available, especially at the language boundary. Report untested features explicitly.

### Packaging

Start with macOS ARM64, then Linux x64 and Windows x64, followed by other targets supported by the upstream host. Use dynamic linking initially; investigate static linking only after the native host and its platform dependencies are understood.

Distribute a standard C3 library package (`.c3l`) with generated declarations, public C3 source, compatible native binaries, upstream revision metadata, checksums, license and third-party notices. Verify the current C3 manifest schema, target identifiers, linking flags and dynamic library discovery rules against the selected compiler. Handle Windows import libraries and macOS loader paths/signing as appropriate. Do not assume linking a native library automatically makes it discoverable when running the application.

End users should not need Cargo, Rust, C3 or .NET installed to run a distributed application. Development builds may require Rust/Cargo to rebuild the native host; applications using prebuilt compatible packages should not need them.

## 13. Milestones and acceptance criteria

| Milestone                    | Deliverable                                                                           | Acceptance criterion                                                                             |
| ---------------------------- | ------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------ |
| M0 — Native interoperability | Pinned native host and raw C3 smoke test                                              | Actual native window opens and closes; ABI checks pass.                                          |
| M1 — Minimal fluent API      | Element builder, checked arena, run(), sizing, flex, alignment, colors, radius, child | Primary centered-box example compiles unchanged, renders correctly and stays centered on resize. |
| M2 — Generation              | Reproducible raw bindings and primitive style generation                              | Generated ABI layout tests pass; rerunning the generator produces no unexpected changes.         |
| M3 — Core UI                 | Text, multiple children, styling, reusable components and growing arena               | Dashboard example renders; UTF-8, ordering and growth tests pass.                                |
| M4 — Events                  | Callback registry, explicit invalidation and state                                    | Counter updates correctly; removed/stale callbacks are handled safely.                           |
| M5 — Retained resources      | Text input, focus, scrolling and supported virtualized controls                       | Input preserves caret/selection across renders; removed resources are released.                  |
| M6 — Distribution            | Multiple windows, target-specific builds and C3 package                               | A clean C3 project builds and runs using the package without .NET or a Rust toolchain.           |
| M7 — Hardening               | Documentation, compatibility tests and benchmarks                                     | Known limitations documented, tests reproducible, performance baselines recorded.                |

Prioritize working vertical slices. Do not implement the entire schema or every public API example before validating the native host. Expand the API only after the preceding acceptance criteria pass.

## 14. Non-goals

- Reimplementing GPUI's renderer, layout, text shaping, windowing or native controls.
- Binding all internal Rust GPUI types directly.
- Introducing a second runtime, JSON protocol, virtual DOM or custom markup language by default.
- Creating a mandatory widget theme or design system.
- Claiming full upstream feature coverage or native performance parity without verification.

## 15. Instructions for the implementing agent

Inspect the existing project before modifying it. Reuse working code and preserve existing comments/docstrings. Establish actual upstream ABI behavior rather than relying on guessed operation IDs or earlier illustrative snippets. Keep the public API in C3 and isolate native implementation details. Favor small, testable changes over speculative abstractions.

For each milestone, report the pinned upstream revision, implementation decisions, commands actually executed, test outcomes and unresolved blockers. Distinguish source inspection from actual compilation and execution. If native builds cannot be run in the available environment, provide a reproducible command and clearly mark the result as unverified. Do not describe simulated output as an actual GPUI screenshot.

The immediate goal is the exact centered-box example in section 2. Once that works, grow the binding into a general-purpose, fluent C3 library by reusing as much of the existing GPUI.NET native host as possible.
