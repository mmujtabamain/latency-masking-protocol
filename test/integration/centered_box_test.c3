module test_integration;

import gpui;
import gpui::abi;
import gpui::protocol;

fn Element render_centered_box()
{
	return gpui::div().size_full().flex().items_center().justify_center().bg(0x18181BFF)
		.child(gpui::div().size(200, 200).rounded(12).bg(0x3B82F6FF));
}

fn void acceptance_example_matches_protocol() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element root = render_centered_box();
	assert(protocol::valid(root));

	abi::RenderArena arena;
	uint root_id = root.id;
	ulong revision;
	protocol::finalize(&arena, &revision);

	assert(api.validate_render(&arena, root_id) == 0);
}