module gpui;

fn Element button(String label)
{
	Element element = protocol::node(abi::COMPONENT_BUTTON);
	protocol::set_node_data(element, label);
	return element.child(text(label));
}