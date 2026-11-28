module test_click;

import gpui;
import gpui::abi;
import gpui::protocol;
import gpui::runtime;

int g_clicks;
ulong g_payload;

fn void bump()
{
	g_clicks++;
}

fn void record_payload(ulong payload)
{
	g_payload = payload;
}

fn void encoded_click_ops_dispatch_and_expire() @test
{
	defer protocol::dispose();
	defer runtime::callbacks_dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	runtime::callbacks_begin();
	Element root = gpui::div()
		.child(gpui::div().on_click(&bump))
		.child(gpui::div().on_click_payload(&record_payload, 1001));
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, root.id) == 0);

	ulong[2] tokens;
	int token_count = 0;
	for (int i = 0; i < arena.op_length; i++)
	{
		if (arena.ops[i].code == abi::OP_ON_MOUSE_DOWN)
		{
			assert(token_count < tokens.len);
			tokens[token_count++] = arena.ops[i].a;
		}
	}
	assert(token_count == tokens.len);
	runtime::callbacks_commit();

	abi::NativeControlEvent event = { .kind = abi::EVENT_MOUSE_DOWN };
	assert(runtime::callbacks_dispatch_control(tokens[0], &event) == 0);
	assert(runtime::callbacks_dispatch_control(tokens[1], &event) == 0);
	assert(g_clicks == 1);
	assert(g_payload == 1001);

	// A later frame that no longer declares the callback must invalidate the token.
	runtime::callbacks_begin();
	runtime::callbacks_commit();
	g_payload = 0;
	assert(runtime::callbacks_dispatch_control(tokens[0], &event) == 0);
	assert(runtime::callbacks_dispatch_control(tokens[1], &event) == 0);
	assert(g_clicks == 1);
	assert(g_payload == 0);
}
