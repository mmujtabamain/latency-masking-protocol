module test_safety;

import gpui;
import gpui::abi;
import gpui::protocol;

fn void self_cycle_is_rejected() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element root = gpui::div();
	root.child(root);

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, root.id) != 0);
}

fn void duplicate_parent_is_rejected() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element child  = gpui::div();
	Element first  = gpui::div().child(child);
	Element second = gpui::div().child(child);
	second.child(first);

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, second.id) != 0);
}

fn void unreachable_node_is_rejected() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element root = gpui::div();
	gpui::div().bg(0x112233FF);

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);
	assert(api.validate_render(&arena, root.id) != 0);
}

fn void stale_handles_and_invalid_roots_are_rejected() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element root = gpui::div();

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);

	assert(!protocol::valid(root));
	root.bg(0x112233FF);
	assert(arena.op_length == 0);
	assert(api.validate_render(&arena, 999) != 0);
}