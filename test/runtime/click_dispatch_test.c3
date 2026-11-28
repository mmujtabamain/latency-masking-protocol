module test_click;

import gpui;
import gpui::abi;
import gpui::protocol;
import gpui::runtime;

int g_clicks;

fn void bump()
{
	g_clicks++;
}

fn void encoded_click_ops_dispatch_and_expire() @test
{
	defer protocol::dispose();
	defer runtime::callbacks_dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	runtime::callbacks_begin();
	Element root = gpui::div().on_click(&bump).child(gpui::text("Click"));
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, root.id) == 0);

	ulong token = 0;
	for (int i = 0; i < arena.op_length; i++)
	{
		if (arena.ops[i].code == abi::OP_ON_MOUSE_DOWN) token = arena.ops[i].a;
	}
	assert(token != 0);
	runtime::callbacks_commit();

	assert(runtime::callbacks_dispatch_click(token) == 0);
	assert(g_clicks == 1);

	// A later frame that no longer declares the callback must invalidate the token.
	runtime::callbacks_begin();
	runtime::callbacks_commit();
	assert(runtime::callbacks_dispatch_click(token) == 0);
	assert(g_clicks == 1);
}