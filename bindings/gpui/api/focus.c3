module gpui;

fn Element Element.focus_target(Element self, String key)
{
	protocol::op_u32(self, abi::OP_RESOURCE_OWNER, 1);
	protocol::op_data(self, abi::OP_FOCUS_TARGET, key);
	return self;
}

fn Element Element.focus_tab_stop(Element self, bool enabled)
{
	protocol::op_u32(self, abi::OP_FOCUS_TAB_STOP, enabled ? 1 : 0);
	return self;
}

fn int focus(String key)
{
	return runtime::dispatch_focus_command(key, abi::COMMAND_FOCUS_FOCUS);
}

fn int blur(String key)
{
	return runtime::dispatch_focus_command(key, abi::COMMAND_FOCUS_BLUR);
}
