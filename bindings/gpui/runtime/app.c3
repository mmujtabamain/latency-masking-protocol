module gpui::runtime;

import gpui::abi;
import gpui::protocol;
import std::io;
import std::os::env;

struct RuntimeState
{
	abi::GpuiDotnetApiV3* api;
	AppOptions options;
	ulong application_id;
	ulong window_id;
	bool running;
	bool trace;
	ulong frames;
}

RuntimeState g_state;

fn int run(AppOptions options)
{
	if (!options.render)
	{
		io::eprintn("gpui: AppOptions.render is required.");
		return -1;
	}
	if (!(options.width > 0) || !(options.height > 0))
	{
		io::eprintn("gpui: AppOptions.width and height must be positive.");
		return -2;
	}

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	if (!api)
	{
		io::eprintn("gpui: could not load the native host (set GPUI_DOTNET_LIB).");
		return -1;
	}

	int status = abi::validate_api(api);
	if (status != 0)
	{
		io::eprintfn("gpui: incompatible native host (status %d).", status);
		return status;
	}

	g_state.api = api;
	g_state.options = options;
	g_state.application_id = 1;
	g_state.window_id = 1;
	g_state.running = false;
	g_state.frames = 0;
	g_state.trace = false;
	String? trace = env::tget_var("GPUI_TRACE");
	if (try value = trace) g_state.trace = value.len > 0;

	abi::ManagedCallbacks callbacks = {
		.struct_size = (uint)abi::ManagedCallbacks::size,
		.render = &render_callback,
		.click = &click_callback,
		.list_render_range = &list_render_range_callback,
		.control_event = &control_event_callback,
		.application_started = &application_started_callback,
		.window_closed = &window_closed_callback,
		.menu_action = &menu_action_callback,
		.dynamic_frame = &dynamic_frame_callback,
		.render_completed = &render_completed_callback,
		.release_artifact = &release_artifact_callback,
		.accept_artifact = &accept_artifact_callback,
		.menu_applied = &menu_applied_callback,
		.window_placement = &window_placement_callback,
		.window_opened = &window_opened_callback,
		.application_ready = &application_ready_callback,
	};

	status = api.run_application(g_state.application_id, &callbacks);
	g_state.running = false;
	protocol::dispose();
	callbacks_dispose();
	return status;
}

fn int notify()
{
	if (!g_state.api || !g_state.running) return -1;
	return g_state.api.notify_view(g_state.window_id);
}

fn int render_callback(ulong session_id, abi::RenderArena* arena, uint* root, ulong* revision)
{
	if (!arena || !root || !revision) return -1;
	if (session_id != g_state.window_id) return -2;

	protocol::begin();
	callbacks_begin();
	Element element = g_state.options.render();
	if (!protocol::valid(element)) return -3;

	protocol::finalize(arena, revision);
	*root = element.id;

	int validation = g_state.api.validate_render(arena, element.id);
	if (validation != 0)
	{
		io::eprintfn("gpui: render arena validation failed with status %d.", validation);
		return validation;
	}

	callbacks_commit();

	g_state.frames++;
	if (g_state.trace)
	{
		io::eprintfn(
			"gpui: submitted frame %d (nodes=%d, ops=%d, children=%d, utf8=%d).",
			g_state.frames,
			arena.node_length,
			arena.op_length,
			arena.child_length,
			arena.utf8_length
		);
	}
	return 0;
}

fn int render_completed_callback(ulong session_id, ulong revision, int status)
{
	if (status != 0)
	{
		io::eprintfn("gpui: render revision %d failed with status %d.", revision, status);
	}
	else if (g_state.trace)
	{
		io::eprintfn("gpui: render revision %d accepted.", revision);
	}
	return 0;
}

fn int click_callback(ulong session_id, ulong token, ulong payload, abi::NativeClickEvent* event)
{
	return callbacks_dispatch_click(token);
}

fn int list_render_range_callback(
	ulong session_id,
	ulong renderer_token,
	ulong source_id,
	uint start,
	uint count,
	abi::RenderArena* arena,
	uint* root,
	ulong* artifact_id
)
{
	return -1;
}

fn int control_event_callback(ulong session_id, ulong token, abi::NativeControlEvent* event)
{
	if (!event) return 0;
	return callbacks_dispatch_control(token, event);
}

fn int dynamic_frame_callback(ulong session_id, uint owner_view)
{
	return 0;
}

fn int release_artifact_callback(ulong session_id, ulong source_id, ulong artifact_id, int status)
{
	return 0;
}

fn int accept_artifact_callback(ulong session_id, ulong source_id, ulong artifact_id)
{
	return 0;
}

fn int menu_action_callback(ulong application_id, ulong action_id)
{
	return 0;
}

fn int menu_applied_callback(ulong application_id, ulong generation)
{
	return 0;
}

fn int window_placement_callback(ulong application_id, ulong window_id, abi::NativeWindowPlacement* placement)
{
	return 0;
}

fn int application_started_callback(ulong application_id)
{
	String title = g_state.options.title;
	if (title.len == 0) title = "GPUI";

	abi::NativeApplicationCommand command = {
		.window_id = g_state.window_id,
		.command = 1,
		.flags = 2,
		.reserved = 0,
		.title = title.ptr,
		.title_length = (int)title.len,
		.reserved2 = 0,
		.left = 0,
		.top = 0,
		.width = g_state.options.width,
		.height = g_state.options.height,
	};

	return g_state.api.dispatch_application_command(application_id, &command);
}

fn int window_opened_callback(ulong application_id, ulong window_id)
{
	g_state.window_id = window_id;
	g_state.running = true;
	return 0;
}

fn int window_closed_callback(ulong application_id, ulong window_id, int status)
{
	if (window_id == g_state.window_id) g_state.running = false;
	return 0;
}

fn int application_ready_callback(ulong application_id)
{
	return 0;
}