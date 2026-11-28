module gpui;

// A transient handle to a node in the current render arena.
struct Element
{
	uint id;
	uint generation;
}

fn Element div()
{
	return protocol::node(abi::COMPONENT_DIV);
}

fn Element text(String value)
{
	Element element = protocol::node(abi::COMPONENT_TEXT);
	protocol::set_node_data(element, value);
	return element;
}

fn Element textf(String format, args...) @format(0)
{
	return text(string::tformat(format, ...args));
}

alias ListItemFn = fn Element(uint index);

fn Element Element.child(Element self, Element child)
{
	protocol::append_child(self, child);
	return self;
}

fn Element Element.children(Element self, Element[] children)
{
	foreach (child : children)
	{
		protocol::append_child(self, child);
	}
	return self;
}