module gpui;

fn Element scroll(String key)
{
	Element element = protocol::node(abi::COMPONENT_SCROLL);
	protocol::set_node_data(element, key);
	protocol::op_u32(element, abi::OP_RESOURCE_OWNER, 1);
	return element;
}

fn Element Element.scroll_y(Element self)
{
	protocol::op_u32(self, abi::OP_SCROLL_AXIS, 0);
	return self;
}

fn Element Element.scroll_x(Element self)
{
	protocol::op_u32(self, abi::OP_SCROLL_AXIS, 1);
	return self;
}

fn Element Element.scroll_both(Element self)
{
	protocol::op_u32(self, abi::OP_SCROLL_AXIS, 2);
	return self;
}

fn Element Element.scrollbar_width(Element self, float width)
{
	protocol::op_f32(self, abi::OP_SCROLLBAR_WIDTH, width);
	return self;
}

fn Element Element.scrollbar_gutter(Element self, bool enabled)
{
	protocol::op_u32(self, abi::OP_SCROLLBAR_GUTTER, enabled ? 1 : 0);
	return self;
}

fn Element Element.show_scrollbar(Element self, bool enabled)
{
	protocol::op_u32(self, abi::OP_SHOW_SCROLLBAR, enabled ? 1 : 0);
	return self;
}

fn Element Element.smooth_scroll(Element self, bool enabled)
{
	protocol::op_u32(self, abi::OP_SMOOTH_SCROLL, enabled ? 1 : 0);
	return self;
}

fn int scroll_to_top(String key)
{
	return runtime::dispatch_scroll_command(key, abi::COMMAND_SCROLL_TO_TOP, 0, 0);
}

fn int scroll_to_bottom(String key)
{
	return runtime::dispatch_scroll_command(key, abi::COMMAND_SCROLL_TO_BOTTOM, 0, 0);
}

fn int scroll_to_offset(String key, float x, float y)
{
	ulong a = (ulong)bitcast(x, uint);
	ulong b = (ulong)bitcast(y, uint);
	return runtime::dispatch_scroll_command(key, abi::COMMAND_SCROLL_TO_OFFSET, a, b);
}