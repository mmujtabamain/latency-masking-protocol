module test_protocol;

import gpui;
import gpui::abi;
import gpui::protocol;

fn void centered_box_arena_validates() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element root = gpui::div().size_full().flex().items_center().justify_center().bg(0x18181BFF)
		.child(gpui::div().size(200, 200).rounded(12).bg(0x3B82F6FF));
	assert(protocol::valid(root));

	abi::RenderArena arena;
	uint root_id = root.id;
	ulong revision;
	protocol::finalize(&arena, &revision);

	assert(root_id == 0);
	assert(revision > 0);
	assert(arena.node_length == 2);
	assert(arena.op_length == 10);
	assert(arena.child_length == 1);
	assert(api.validate_render(&arena, root_id) == 0);
}