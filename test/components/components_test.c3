module test_components;

import gpui;
import gpui::abi;
import gpui::protocol;
import gpui::runtime;

int g_changes;
String g_last_change;
int g_clicks;

fn void record_change(String value)
{
	g_changes++;
	g_last_change = value;
}

fn void record_click()
{
	g_clicks++;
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