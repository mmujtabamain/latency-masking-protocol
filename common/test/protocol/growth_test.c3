module test_growth;

import gpui;
import gpui::abi;
import gpui::protocol;

const int CHILD_COUNT = 200;

fn void arena_grows_without_losing_records() @test
{
	defer protocol::dispose();

	protocol::begin();
	Element root = gpui::div();
	for (int i = 0; i < CHILD_COUNT; i++)
	{
		root.child(gpui::div().bg(0x202020FF).size(10, 10));
	}
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);

	assert(arena.node_length == CHILD_COUNT + 1);
	assert(arena.op_length == CHILD_COUNT * 3);
	assert(arena.child_length == CHILD_COUNT);
	assert(arena.node_capacity >= CHILD_COUNT + 1);
	assert(arena.op_capacity >= CHILD_COUNT * 3);
	assert(arena.child_capacity >= CHILD_COUNT);

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);
	assert(api.validate_render(&arena, root.id) == 0);
}