module gpui;

fn Element input(String key)
{
	Element element = protocol::node(abi::COMPONENT_INPUT);
	protocol::set_node_data_parts(element, key, "", "");
	protocol::op_u32(element, abi::OP_RESOURCE_OWNER, 1);
	return element;
}

fn String input_field(Element element, int index)
{
	String data = protocol::node_data(element);
	int start   = 0;
	int field   = 0;
	for (int i = 0; i <= (int)data.len; i++)
	{
		if (i == (int)data.len || data[i] == 0)
		{
			if (field == index)
			{
				if (start == i) return "";
				return data[start:i - start];
			}
			field++;
			start = i + 1;
		}
	}
	return "";
}

fn Element Element.placeholder(Element self, String value)
{
	protocol::set_node_data_parts(self, input_field(self, 0), input_field(self, 1), value);
	return self;
}

fn Element Element.value(Element self, String value)
{
	protocol::set_node_data_parts(self, input_field(self, 0), value, input_field(self, 2));
	return self;
}

fn Element Element.on_change(Element self, ChangeCallback callback)
{
	protocol::op_callback(self, abi::OP_INPUT_ON_CHANGED, runtime::register_change(callback));
	return self;
}

fn Element Element.on_submit(Element self, SubmitCallback callback)
{
	protocol::op_callback(self, abi::OP_INPUT_ON_SUBMITTED, runtime::register_submit(callback));
	return self;
}

fn Element Element.on_focus_changed(Element self, FocusChangedCallback callback)
{
	protocol::op_callback(self, abi::OP_INPUT_ON_FOCUS_CHANGED, runtime::register_focus_changed(callback));
	return self;
}

fn int set_input_value(String key, String value)
{
	return runtime::dispatch_input_command(key, abi::COMMAND_INPUT_SET_VALUE, value);
}

fn int focus_input(String key)
{
	return runtime::dispatch_input_command(key, abi::COMMAND_INPUT_FOCUS, "");
}

fn int blur_input(String key)
{
	return runtime::dispatch_input_command(key, abi::COMMAND_INPUT_BLUR, "");
}

fn int select_all_input(String key)
{
	return runtime::dispatch_input_command(key, abi::COMMAND_INPUT_SELECT_ALL, "");
}
