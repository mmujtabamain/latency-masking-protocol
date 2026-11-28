module gpui;

fn Element checkbox(String label, bool checked)
{
	Element element = protocol::node(abi::COMPONENT_CHECKBOX);
	protocol::set_node_data(element, label);
	protocol::op_u32(element, abi::OP_CHECKED, checked ? 1 : 0);
	return element.child(text(label));
}
