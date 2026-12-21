module test_components;

import gpui;
import gpui::abi;
import gpui::protocol;
import gpui::runtime;

int g_changes;
String g_last_change;
int g_clicks;
int g_focus_events;
bool g_input_focused;

fn void record_change(String value)
{
	g_changes++;
	g_last_change = value;
}

fn void record_click()
{
	g_clicks++;
}

fn void record_key(KeyEvent event)
{
}

fn void record_focus(bool focused)
{
	g_focus_events++;
	g_input_focused = focused;
}

fn ulong find_op(abi::RenderArena* arena, ushort code)
{
	for (int i = 0; i < arena.op_length; i++)
	{
		if (arena.ops[i].code == code) return arena.ops[i].a;
	}
	return 0;
}

fn void input_encodes_resource_and_change() @test
{
	defer protocol::dispose();
	defer runtime::callbacks_dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	runtime::callbacks_begin();
	Element input = gpui::input("username").value("alice").placeholder("Enter username").on_change(&record_change);
	assert(protocol::valid(input));
	assert(protocol::node_data(input).len == 29);

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, input.id) == 0);
	assert(find_op(&arena, abi::OP_RESOURCE_OWNER) == 1);
	ulong token = find_op(&arena, abi::OP_INPUT_ON_CHANGED);
	assert(token != 0);
	runtime::callbacks_commit();

	char* text = "bob";
	abi::NativeControlEvent event = {
		.kind = abi::EVENT_INPUT_CHANGED,
		.flags = 0,
		.reserved = 0,
		.revision = 1,
		.data = text,
		.data_length = 3,
		.reserved2 = 0,
	};
	assert(runtime::callbacks_dispatch_control(token, &event) == 0);
	assert(g_changes == 1);
	assert(g_last_change.len == 3);

	runtime::callbacks_begin();
	runtime::callbacks_commit();
	assert(runtime::callbacks_dispatch_control(token, &event) == 0);
	assert(g_changes == 1);
}

fn void input_focus_changes_dispatch() @test
{
	defer protocol::dispose();
	defer runtime::callbacks_dispose();

	protocol::begin();
	runtime::callbacks_begin();
	Element input = gpui::input("delay").on_focus_changed(&record_focus);
	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api && api.validate_render(&arena, input.id) == 0);
	ulong token = find_op(&arena, abi::OP_INPUT_ON_FOCUS_CHANGED);
	assert(token != 0);
	runtime::callbacks_commit();

	abi::NativeControlEvent event = { .kind = abi::EVENT_INPUT_FOCUS_CHANGED, .flags = 1 };
	assert(runtime::callbacks_dispatch_control(token, &event) == 0);
	assert(g_focus_events == 1 && g_input_focused);
	event.flags = 0;
	assert(runtime::callbacks_dispatch_control(token, &event) == 0);
	assert(g_focus_events == 2 && !g_input_focused);
}

fn void scroll_encodes_axis_and_gutter() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element scroll = gpui::scroll("main").scroll_both().scrollbar_gutter(true).child(gpui::text("content"));
	assert(protocol::valid(scroll));
	assert(protocol::node_data(scroll).len == 4);

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, scroll.id) == 0);
	assert(find_op(&arena, abi::OP_RESOURCE_OWNER) == 1);
	assert(find_op(&arena, abi::OP_SCROLL_AXIS) == 2);
	assert(find_op(&arena, abi::OP_SCROLLBAR_GUTTER) == 1);
}

fn void button_and_image_validate() @test
{
	defer protocol::dispose();
	defer runtime::callbacks_dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	runtime::callbacks_begin();
	Element root = gpui::div().child(gpui::button("Increment").on_click(&record_click))
		.child(gpui::image("assets/sample.png").object_fit(2).grayscale(true));
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, root.id) == 0);
	ulong click_token = find_op(&arena, abi::OP_ON_CLICK);
	assert(click_token != 0);
	assert(find_op(&arena, abi::OP_IMAGE_OBJECT_FIT) == 2);
	runtime::callbacks_commit();
	assert(runtime::callbacks_dispatch_click(click_token) == 0);
	assert(g_clicks == 1);
}

fn void hover_and_active_paint_ops_validate() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element root = gpui::checkbox("Show server positions", true)
		.text_color(0xD4D4D8FF)
		.hover_bg(0x27272AFF).hover_text_color(0xFAFAFAFF)
		.active_bg(0x3F3F46FF).active_text_color(0xFFFFFFFF);
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, root.id) == 0);
	assert(find_op(&arena, abi::OP_HOVER_BACKGROUND_RGBA) == 0x27272AFF);
	assert(find_op(&arena, abi::OP_HOVER_TEXT_RGBA) == 0xFAFAFAFF);
	assert(find_op(&arena, abi::OP_ACTIVE_BACKGROUND_RGBA) == 0x3F3F46FF);
	assert(find_op(&arena, abi::OP_ACTIVE_TEXT_RGBA) == 0xFFFFFFFF);
}

fn void focus_key_and_offsets_validate() @test
{
	defer protocol::dispose();
	defer runtime::callbacks_dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	runtime::callbacks_begin();
	Element world = gpui::div().size_full().focus_target("world").focus_tab_stop(true).on_key_down(&record_key)
		.on_key_up(&record_key)
		.child(gpui::div().absolute().left(12).top(34).size(20, 20));
	Element root = gpui::div().size(400, 300).child(world);
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, root.id) == 0);
	assert(find_op(&arena, abi::OP_RESOURCE_OWNER) == 1);
	assert(find_op(&arena, abi::OP_FOCUS_TAB_STOP) == 1);
	assert(find_op(&arena, abi::OP_ON_KEY_DOWN) != 0);
	assert(find_op(&arena, abi::OP_ON_KEY_UP) != 0);

	bool found_focus = false;
	bool found_left  = false;
	bool found_top   = false;
	for (int i = 0; i < arena.op_length; i++)
	{
		if (arena.ops[i].code == abi::OP_FOCUS_TARGET) found_focus = true;
		if (arena.ops[i].code == abi::OP_LEFT_PX) found_left = arena.ops[i].a == (ulong)bitcast(12.0f, uint);
		if (arena.ops[i].code == abi::OP_TOP_PX) found_top = arena.ops[i].a == (ulong)bitcast(34.0f, uint);
	}
	assert(found_focus);
	assert(found_left);
	assert(found_top);
}
