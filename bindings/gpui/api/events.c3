module gpui;

fn bool is_click_component(ushort component)
{
	return component == abi::COMPONENT_BUTTON || component == abi::COMPONENT_CHECKBOX
		|| component == abi::COMPONENT_RADIO;
}

fn Element Element.on_click(Element self, ClickCallback callback)
{
	ulong id         = runtime::register_click(callback);
	ushort component = protocol::component(self);
	if (is_click_component(component))
	{
		protocol::op_callback(self, abi::OP_ON_CLICK, id);
	}
	else if (component == abi::COMPONENT_DIV)
	{
		// Plain divs are not native interactive components. The host still
		// delivers key/mouse observers for them, so route the click through the
		// mouse-down event.
		protocol::op_callback(self, abi::OP_ON_MOUSE_DOWN, id);
	}
	return self;
}

fn Element Element.on_mouse_down(Element self, ClickCallback callback)
{
	ulong id = runtime::register_click(callback);
	protocol::op_callback(self, abi::OP_ON_MOUSE_DOWN, id);
	return self;
}

fn Element Element.on_mouse_up(Element self, ClickCallback callback)
{
	ulong id = runtime::register_click(callback);
	protocol::op_callback(self, abi::OP_ON_MOUSE_UP, id);
	return self;
}