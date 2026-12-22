module gpui;

fn bool is_click_component(ushort component)
{
	return component == abi::COMPONENT_BUTTON || component == abi::COMPONENT_CHECKBOX
		|| component == abi::COMPONENT_RADIO;
}

fn Element emit_click(Element self, ulong id)
{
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

fn Element Element.on_click(Element self, ClickCallback callback)
{
	return emit_click(self, runtime::register_click(callback));
}

fn Element Element.on_click_payload(Element self, ClickPayloadCallback callback, ulong payload)
{
	return emit_click(self, runtime::register_click_payload(callback, payload));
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

fn Element Element.on_key_down(Element self, KeyCallback callback)
{
	protocol::op_callback(self, abi::OP_ON_KEY_DOWN, runtime::register_key(callback));
	return self;
}

fn Element Element.on_key_up(Element self, KeyCallback callback)
{
	protocol::op_callback(self, abi::OP_ON_KEY_UP, runtime::register_key(callback));
	return self;
}