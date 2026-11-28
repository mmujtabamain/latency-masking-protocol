module test_list;

import gpui;
import gpui::abi;
import gpui::protocol;
import gpui::runtime;

fn Element list_item(uint index)
{
	return gpui::textf("Item %d", index);
}

fn void list_batches_render_requested_range() @test
{
	defer protocol::dispose();
	defer runtime::lists_dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element list = gpui::list("items", 100, &list_item, 48, 40);
	assert(protocol::valid(list));

	abi::RenderArena main_arena;
	ulong revision;
	protocol::finalize(&main_arena, &revision);
	assert(api.validate_render(&main_arena, list.id) == 0);

	ulong token = 0;
	for (int i = 0; i < main_arena.op_length; i++)
	{
		if (main_arena.ops[i].code == abi::OP_LIST_RENDERER) token = main_arena.ops[i].a;
	}
	assert(token != 0);

	abi::RenderArena batch;
	uint batch_root;
	ulong artifact;
	assert(runtime::render_list_range(token, 48, 48, &batch, &batch_root, &artifact) == 0);
	assert(artifact != 0);
	assert(batch.node_length == 49);
	assert(batch.child_length == 48);
	assert(api.validate_render(&batch, batch_root) == 0);
}