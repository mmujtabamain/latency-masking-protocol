module gpui::runtime;

import gpui::abi;
import gpui::protocol;
import std::io;
import std::os;
import std::os::env;

const int MAX_WINDOWS = 16;
alias ViewportSizeFn = fn void(float* width, float* height);

struct WindowState
{
	ulong id;
	AppOptions options;
	bool open;
}

struct RuntimeState
{
	abi::GpuiDotnetApiV3* api;
	ViewportSizeFn viewport_size;
	ulong application_id;
	ulong active_window_id;
	bool running;
	bool trace;
	ulong frames;
	int window_count;
	ulong next_window_id;
	WindowState[MAX_WINDOWS] windows;
}

RuntimeState g_state;

fn WindowState* find_window(ulong id)
{
	for (int i = 0; i < MAX_WINDOWS; i++)
	{
		if (g_state.windows[i].open && g_state.windows[i].id == id) return &g_state.windows[i];
	}
	return null;
}

fn WindowState* alloc_window()
{
	for (int i = 0; i < MAX_WINDOWS; i++)
	{
		if (!g_state.windows[i].open) return &g_state.windows[i];
	}
	return null;
}

fn WindowState* active_window()
{
	if (g_state.active_window_id == 0) return null;
	return find_window(g_state.active_window_id);
}

fn int dispatch_open(WindowState* window, ulong application_id)
{
	String title = window.options.title;
	if (title.len == 0) title = "GPUI";

	// Bit 0 of the host's Open flags marks an explicit top-left position; bit 1 activates
	// the window. Without the position bit the host centers the window.
	bool positioned = window.options.has_position;
	ushort flags = positioned ? 3 : 2;
	abi::NativeApplicationCommand command = {
		.window_id = window.id,
		.command = 1,
		.flags = flags,
		.reserved = 0,
		.title = title.ptr,
		.title_length = (int)title.len,
		.reserved2 = 0,
		.left = positioned ? window.options.left : 0,
		.top = positioned ? window.options.top : 0,
		.width = window.options.width,
		.height = window.options.height,
	};
	return g_state.api.dispatch_application_command(application_id, &command);
}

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
	g_state.viewport_size = (ViewportSizeFn)os::dlsym(abi::g_library, "gpui_dotnet_render_viewport");
	g_state.application_id = 1;
	g_state.active_window_id = 1;
	g_state.running = false;
	g_state.frames = 0;
	g_state.trace = false;
	g_state.window_count = 0;
	g_state.next_window_id = 1;
	for (int i = 0; i < MAX_WINDOWS; i++)
	{
		g_state.windows[i].open = false;
	}

	String? trace = env::tget_var("GPUI_TRACE");
	if (try value = trace) g_state.trace = value.len > 0;

	WindowState* initial = &g_state.windows[0];
	initial.id = g_state.next_window_id++;
	initial.options = options;
	initial.open = true;
	g_state.window_count = 1;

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
	lists_dispose();
	return status;
}

fn int open_window(AppOptions options)
{
	if (!g_state.api || !g_state.running) return -1;
	if (!options.render || !(options.width > 0) || !(options.height > 0)) return -2;

	WindowState* window = alloc_window();
	if (!window) return -3;

	window.id = g_state.next_window_id++;
	window.options = options;
	window.open = true;
	g_state.window_count++;

	int status = dispatch_open(window, g_state.application_id);
	if (status != 0)
	{
		window.open = false;
		g_state.window_count--;
		return status;
	}

	g_state.active_window_id = window.id;
	return 0;
}


fn int close_window(ulong window_id)
{
	if (!g_state.api || !g_state.running) return -1;
	abi::NativeApplicationCommand command = {
		.window_id = window_id,
		.command = 2,
		.flags = 0,
		.reserved = 0,
		.title = null,
		.title_length = 0,
		.reserved2 = 0,
		.left = 0,
		.top = 0,
		.width = 0,
		.height = 0,
	};
	return g_state.api.dispatch_application_command(g_state.application_id, &command);
}

fn int close_active_window()
{
	WindowState* window = active_window();
	if (!window) return -1;
	return close_window(window.id);
}

fn int notify()
{
	WindowState* window = active_window();
	if (!window) return -1;
	return g_state.api.notify_view(window.id);
}

fn int notify_window(ulong window_id)
{
	WindowState* window = find_window(window_id);
	if (!window) return -1;
	return g_state.api.notify_view(window.id);
}

fn void viewport_size(float* width, float* height)
{
	if (!g_state.viewport_size) return;
	float w;
	float h;
	g_state.viewport_size(&w, &h);
	if (w > 0 && h > 0)
	{
		*width = w;
		*height = h;
	}
}

fn int render_callback(ulong session_id, abi::RenderArena* arena, uint* root, ulong* revision)
{
	if (!arena || !root || !revision) return -1;
	WindowState* window = find_window(session_id);
	if (!window) return -2;

	protocol::begin();
	callbacks_begin();
	Element element = window.options.render();
	if (!protocol::valid(element)) return -3;

	uint stray;
	int detached = protocol::detached(element.id, &stray);
	if (detached)
	{
		io::eprintfn("gpui: %d element(s) were built but never attached (first: node %d, component %d); the host will reject this frame.",
			detached, stray, protocol::component({ .id = stray, .generation = protocol::g_generation }));
	}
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
			"gpui: window %d submitted frame %d (nodes=%d, ops=%d, children=%d, utf8=%d).",
			window.id,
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
		io::eprintfn("gpui: window %d render revision %d failed with status %d.", session_id, revision, status);
	}
	else if (g_state.trace)
	{
		io::eprintfn("gpui: window %d render revision %d accepted.", session_id, revision);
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
	return render_list_range(renderer_token, start, count, arena, root, artifact_id);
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
	for (int i = 0; i < MAX_WINDOWS; i++)
	{
		if (!g_state.windows[i].open) continue;
		int status = dispatch_open(&g_state.windows[i], application_id);
		if (status != 0) return status;
	}
	return 0;
}

fn int window_opened_callback(ulong application_id, ulong window_id)
{
	WindowState* window = find_window(window_id);
	if (!window) return 0;
	g_state.active_window_id = window_id;
	g_state.running = true;
	return 0;
}

fn int window_closed_callback(ulong application_id, ulong window_id, int status)
{
	WindowState* window = find_window(window_id);
	if (!window) return 0;
	window.open = false;
	if (g_state.window_count > 0) g_state.window_count--;
	if (g_state.active_window_id == window_id)
	{
		g_state.active_window_id = 0;
		for (int i = 0; i < MAX_WINDOWS; i++)
		{
			if (g_state.windows[i].open)
			{
				g_state.active_window_id = g_state.windows[i].id;
				break;
			}
		}
	}
	if (g_state.window_count == 0) g_state.running = false;
	return 0;
}

fn int application_ready_callback(ulong application_id)
{
	return 0;
}
