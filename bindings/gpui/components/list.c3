module gpui;

fn Element list(String key, uint item_count, ListItemFn render, uint batch_size = 48, float item_extent = 40)
{
	Element element = protocol::node(abi::COMPONENT_LIST);
	protocol::set_node_data(element, key);
	protocol::op_u32(element, abi::OP_RESOURCE_OWNER, 1);
	protocol::op_u32(element, abi::OP_LIST_ITEM_COUNT, item_count);
	protocol::op_u32(element, abi::OP_LIST_BATCH_SIZE, batch_size == 0 ? 48 : batch_size);
	protocol::op_f32(element, abi::OP_LIST_ESTIMATED_ITEM_EXTENT_PX, item_extent > 0 ? item_extent : 40);

	ulong token = runtime::register_list_renderer(key, render);
	if (token != 0) protocol::op_callback(element, abi::OP_LIST_RENDERER, token);
	return element;
}