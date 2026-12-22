# Native ABI

## Pinned upstream

| Item | Value |
| --- | --- |
| Repository | `https://github.com/akeit0/gpui-dotnet` |
| Commit | `d27731929f559a2524e8cd8dad7b0a98ad983641` (2026-09-26) |
| Submodule `external/gpui-kit` | `d8e1e1dae939ee712c32b2996f6567f98aea2362` |
| ABI version | `11` |
| Schema hash | `0xCEAECEE683E3F851` |
| Host crate | `crates/gpui-dotnet/hosts/default` |
| Library name | `gpui_dotnet` (`cdylib`) |
| Entry point | `gpui_dotnet_get_api(uint32_t requested_version)` |
| License | MIT (GPUI.NET); see `common/vendor/gpui-dotnet/LICENSE` and `NOTICE` |

The host is vendored at `common/vendor/gpui-dotnet/` and is not modified by this
project. Only the copied release dylib is post-processed for the macOS 27 linker
issue described in `docs/packaging.md`.

## Toolchain

- C3 `0.8.6` (project-local `common/c3/c3c`)
- Rust/Cargo `1.95.0`, macOS ARM64
- macOS `27.2.1`, Xcode 21 (`ld-27106.1`)
- Native dependencies: macOS system frameworks (AppKit, Metal, CoreText,
  CoreGraphics, QuartzCore, and related frameworks) and libSystem. The .NET
  runtime is not used.

## Entry table

`gpui_dotnet_get_api` returns `GpuiDotnetApiV3*`, or null when the requested
version is not 11.

```c
struct GpuiDotnetApiV3 {
    uint32_t struct_size;          // 88
    uint32_t abi_version;          // 11
    uint64_t schema_hash;          // 0xCEAECEE683E3F851
    ValidateRenderFn validate_render;
    RunApplicationFn run_application;
    NotifyViewFn notify_view;
    DispatchCommandFn dispatch_command;
    DispatchApplicationCommandFn dispatch_application_command;
    DispatchApplicationMenuFn dispatch_application_menu;
    SupportsExtensionFn supports_extension;
    DispatchExtensionCommandFn dispatch_extension_command;
    InvalidateArtifactsFn invalidate_artifacts;
};
```

All function pointers are non-null in a valid host. The C3 loader checks every
slot and the struct size before running the application.

## Struct layout

| Struct | Size (bytes) |
| --- | --- |
| `NodeRecord` | 12 |
| `OpRecord` | 24 |
| `ChildRecord` | 8 |
| `RenderArena` | 88 |
| `ManagedCallbacks` | 128 (16 pointers) |
| `GpuiDotnetApiV3` | 88 |
| `NativeClickEvent` | 16 |
| `NativeResourceCommand` | 56 |
| `NativeExtensionCommand` | 96 |
| `NativeControlEvent` | 32 |
| `NativeApplicationCommand` | 48 |
| `NativeWindowPlacement` | 24 |
| `NativeMenuCommand` | 32 |
| `NativeMenuRecord` | 32 |

`common/test/abi/layout_test.c3` asserts these sizes at compile time.

`RenderArena` field order:

```c
NodeRecord* nodes;  int node_length;  int node_capacity;
OpRecord*   ops;    int op_length;    int op_capacity;
ChildRecord* children; int child_length; int child_capacity;
char* utf8;         int utf8_length;  int utf8_capacity;
uint32_t generation;
uint32_t flags;                       // must be 0
int32_t required_node_capacity;       // must be 0
int32_t required_op_capacity;         // must be 0
int32_t required_child_capacity;      // must be 0
int32_t required_utf8_capacity;       // must be 0
```

## Value kinds

| Name | Value | Payload |
| --- | --- | --- |
| `None` | 0 | `a = 0`, `b = 0` |
| `F32` | 1 | low 32 bits of `a` are the float bits; `b = 0` |
| `U32` | 2 | low 32 bits of `a`; `b = 0` |
| `Callback` | 3 | reserved |
| `U64` | 4 | all of `a`; `b = 0` |
| `F32x2` | 5 | two floats packed into `a`; `b = 0` |
| `Data` | 6 | `a` is the UTF-8 byte offset, `b` is the byte length |

## Operations used by the public API

| Operation | ID | Kind |
| --- | --- | --- |
| `OP_FLEX` | 102 | None |
| `OP_ITEMS_CENTER` | 109 | None |
| `OP_JUSTIFY_CENTER` | 114 | None |
| `OP_V_STACK` | 124 | None |
| `OP_HEIGHT_PERCENT` | 204 | F32 |
| `OP_HEIGHT_PX` | 205 | F32 |
| `OP_WIDTH_PERCENT` | 223 | F32 |
| `OP_WIDTH_PX` | 224 | F32 |
| `OP_BACKGROUND_RGBA` | 500 | U32 |
| `OP_RADIUS_PX` | 510 | F32 |
| `OP_TEXT_RGBA` | 617 | U32 |

Component IDs: `COMPONENT_DIV = 1`, `COMPONENT_TEXT = 2`.

Colors are `0xRRGGBBAA`. Dimensions are logical pixels.

## Callback table

`ManagedCallbacks` has 15 slots in this order:

1. `render`
2. `click`
3. `list_render_range`
4. `control_event`
5. `application_started`
6. `window_closed`
7. `menu_action`
8. `dynamic_frame`
9. `render_completed`
10. `release_artifact`
11. `accept_artifact`
12. `menu_applied`
13. `window_placement`
14. `window_opened`
15. `application_ready`

All slots must be non-null before `run_application`. Unused slots return zero.

`render` must return 0 and fill the arena descriptor. The host then calls
`render_completed(session_id, revision, status)` exactly once; status 0 accepts
the frame. `revision` must increase for every accepted frame.

`application_started` runs before GPUI initialization. The runtime enqueues the
initial `Open` command there. `window_opened` supplies the window ID that is
also used as the render session ID.

## Window open command

`NativeApplicationCommand` with:

- `window_id`: nonzero (the runtime uses 1)
- `command`: 1 (`Open`)
- `flags`: 2 (activate)
- `title`: UTF-8 pointer and length
- `width`, `height`: positive logical pixels
- all reserved fields: 0

## Render validation rules

The host rejects a frame when any of the following hold:

- generation is zero
- flags or any `required_*_capacity` is nonzero
- root is out of range
- a node is unreachable from the root
- a child has more than one parent
- a cycle exists
- tree depth exceeds 128
- a float is not finite
- an operation's value kind does not match its schema metadata
- a text or data payload is out of range

The C3 runtime calls `validate_render` locally before returning from its render
callback, so failures are reported with the host's numeric status.
