module gpui;

fn Element image(String source)
{
	Element element = protocol::node(abi::COMPONENT_IMAGE);
	protocol::set_node_data(element, source);
	return element;
}

fn Element Element.object_fit(Element self, uint fit)
{
	protocol::op_u32(self, abi::OP_IMAGE_OBJECT_FIT, fit);
	return self;
}

fn Element Element.grayscale(Element self, bool enabled)
{
	protocol::op_u32(self, abi::OP_IMAGE_GRAYSCALE, enabled ? 1 : 0);
	return self;
}