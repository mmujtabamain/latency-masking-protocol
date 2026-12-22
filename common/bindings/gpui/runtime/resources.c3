module gpui::runtime;

import gpui::abi;

fn int dispatch_resource_command(
	uint owner_view,
	ushort kind,
	ushort command,
	String key,
	String data,
	ulong a,
	ulong b
)
{
	if (!g_state.api || !g_state.running) return -1;
	WindowState* window = active_window();
	if (!window) return -1;
	abi::NativeResourceCommand record = {
		.owner_view = owner_view,
		.resource_kind = kind,
		.command = command,
		.key = key.ptr,
		.key_length = (int)key.len,
		.data = data.ptr,
		.data_length = (int)data.len,
		.reserved = 0,
		.a = a,
		.b = b,
	};
	return g_state.api.dispatch_command(window.id, &record);
}

fn int dispatch_input_command(String key, ushort command, String data)
{
	return dispatch_resource_command(1, abi::RESOURCE_INPUT, command, key, data, 0, 0);
}

fn int dispatch_scroll_command(String key, ushort command, ulong a, ulong b)
{
	return dispatch_resource_command(1, abi::RESOURCE_SCROLL, command, key, "", a, b);
}

fn int dispatch_focus_command(String key, ushort command)
{
	return dispatch_resource_command(1, abi::RESOURCE_FOCUS, command, key, "", 0, 0);
}