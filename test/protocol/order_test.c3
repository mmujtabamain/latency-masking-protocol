module test_order;

import gpui;
import gpui::abi;
import gpui::protocol;

fn void children_keep_submission_order() @test
{
	defer protocol::dispose();

	protocol::begin();
	Element first  = gpui::div().bg(0x111111FF);
	Element second = gpui::div().bg(0x222222FF);
	Element third  = gpui::div().bg(0x333333FF);
	Element root   = gpui::div().children({ first, second, third });
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);

	assert(arena.child_length == 3);
	assert(arena.children[0].parent == root.id);
	assert(arena.children[0].child == first.id);
	assert(arena.children[1].parent == root.id);
	assert(arena.children[1].child == second.id);
	assert(arena.children[2].parent == root.id);
	assert(arena.children[2].child == third.id);

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);
	assert(api.validate_render(&arena, root.id) == 0);
}