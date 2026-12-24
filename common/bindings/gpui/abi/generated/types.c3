module gpui::abi;

// Exact C ABI declarations for GPUI.NET's native host.
//
// Layout source: common/vendor/gpui-dotnet/crates/gpui-dotnet/src/abi.rs
// Pinned revision: d27731929f559a2524e8cd8dad7b0a98ad983641
// ABI version: 11

struct NodeRecord
{
	ushort component;
	ushort flags;
	uint data_offset;
	uint data_length;
}

struct OpRecord
{
	uint node;
	ushort code;
	ushort value_kind;
	ulong a;
	ulong b;
}

struct ChildRecord
{
	uint parent;
	uint child;
}

struct RenderArena
{
	NodeRecord* nodes;
	int node_length;
	int node_capacity;
	OpRecord* ops;
	int op_length;
	int op_capacity;
	ChildRecord* children;
	int child_length;
	int child_capacity;
	char* utf8;
	int utf8_length;
	int utf8_capacity;
	uint generation;
	uint flags;
	int required_node_capacity;
	int required_op_capacity;
	int required_child_capacity;
	int required_utf8_capacity;
}

struct NativeClickEvent
{
	float x;
	float y;
	uint buttons;
	uint modifiers;
}

struct NativeResourceCommand
{
	uint owner_view;
	ushort resource_kind;
	ushort command;
	char* key;
	int key_length;
	char* data;
	int data_length;
	uint reserved;
	ulong a;
	ulong b;
}

struct NativeExtensionCommand
{
	uint owner_view;
	ushort command;
	ushort flags;
	uint schema_version;
	uint reserved;
	ulong schema_hash;
	ulong expected_revision;
	char* extension_id;
	int extension_id_length;
	char* component_kind;
	int component_kind_length;
	char* key;
	int key_length;
	char* payload;
	int payload_length;
}

struct NativeControlEvent
{
	ushort kind;
	ushort flags;
	uint reserved;
	ulong revision;
	char* data;
	int data_length;
	uint reserved2;
}

struct NativeApplicationCommand
{
	ulong window_id;
	ushort command;
	ushort flags;
	uint reserved;
	char* title;
	int title_length;
	uint reserved2;
	float left;
	float top;
	float width;
	float height;
}

struct NativeWindowPlacement
{
	float left;
	float top;
	float width;
	float height;
	uint state;
	uint reserved;
}

struct NativeArtifactKey
{
	ulong source;
	ulong artifact;
}

struct NativeMenuCommand
{
	NativeMenuRecord* items;
	int item_length;
	uint reserved;
	uint reserved2;
	ulong generation;
}

struct NativeMenuRecord
{
	uint parent;
	ushort kind;
	ushort flags;
	ulong action_id;
	char* title;
	int title_length;
	uint reserved;
}

alias ValidateRenderFn = fn int(RenderArena* arena, uint root);
alias RunApplicationFn = fn int(ulong application_id, ManagedCallbacks* callbacks);
alias NotifyViewFn = fn int(ulong view_id);
alias DispatchCommandFn = fn int(ulong view_id, NativeResourceCommand* command);
alias DispatchApplicationCommandFn = fn int(ulong application_id, NativeApplicationCommand* command);
alias DispatchApplicationMenuFn = fn int(ulong application_id, NativeMenuCommand* command);
alias SupportsExtensionFn = fn int(char* extension_id, int id_length, uint version, ulong schema_hash);
alias DispatchExtensionCommandFn = fn int(ulong view_id, NativeExtensionCommand* command);
alias InvalidateArtifactsFn = fn int(ulong view_id, NativeArtifactKey* keys, int count);

struct GpuiDotnetApiV3
{
	uint struct_size;
	uint abi_version;
	ulong schema_hash;
	ValidateRenderFn validate_render;
	RunApplicationFn run_application;
	NotifyViewFn notify_view;
	DispatchCommandFn dispatch_command;
	DispatchApplicationCommandFn dispatch_application_command;
	DispatchApplicationMenuFn dispatch_application_menu;
	SupportsExtensionFn supports_extension;
	DispatchExtensionCommandFn dispatch_extension_command;
	InvalidateArtifactsFn invalidate_artifacts;
}

alias ManagedRenderFn = fn int(ulong session_id, RenderArena* arena, uint* root, ulong* revision);
alias ManagedRenderCompletedFn = fn int(ulong session_id, ulong revision, int status);
alias ManagedClickFn = fn int(ulong session_id, ulong view_id, ulong payload, NativeClickEvent* event);
alias ManagedListRenderRangeFn = fn int(
	ulong session_id,
	ulong renderer_token,
	ulong source_id,
	uint start,
	uint count,
	RenderArena* arena,
	uint* root,
	ulong* artifact_id
);
alias ManagedReleaseArtifactFn = fn int(ulong session_id, ulong source_id, ulong artifact_id, int status);
alias ManagedAcceptArtifactFn = fn int(ulong session_id, ulong source_id, ulong artifact_id);
alias ManagedDynamicFrameFn = fn int(ulong session_id, uint owner_view);
alias ManagedControlEventFn = fn int(ulong session_id, ulong view_id, NativeControlEvent* event);
alias ManagedApplicationStartedFn = fn int(ulong application_id);
alias ManagedApplicationReadyFn = fn int(ulong application_id);
alias ManagedWindowClosedFn = fn int(ulong application_id, ulong window_id, int status);
alias ManagedWindowOpenedFn = fn int(ulong application_id, ulong window_id);
alias ManagedWindowPlacementFn = fn int(ulong application_id, ulong window_id, NativeWindowPlacement* placement);
alias ManagedMenuActionFn = fn int(ulong application_id, ulong action_id);
alias ManagedMenuAppliedFn = fn int(ulong application_id, ulong generation);

struct ManagedCallbacks
{
	uint struct_size;
	ManagedRenderFn render;
	ManagedClickFn click;
	ManagedListRenderRangeFn list_render_range;
	ManagedControlEventFn control_event;
	ManagedApplicationStartedFn application_started;
	ManagedWindowClosedFn window_closed;
	ManagedMenuActionFn menu_action;
	ManagedDynamicFrameFn dynamic_frame;
	ManagedRenderCompletedFn render_completed;
	ManagedReleaseArtifactFn release_artifact;
	ManagedAcceptArtifactFn accept_artifact;
	ManagedMenuAppliedFn menu_applied;
	ManagedWindowPlacementFn window_placement;
	ManagedWindowOpenedFn window_opened;
	ManagedApplicationReadyFn application_ready;
}