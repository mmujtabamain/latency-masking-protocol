module gpui;

// Hand-written composition over the generated primitive style methods.

fn Element Element.size(Element self, float width, float height)
{
	return self.width(width).height(height);
}

fn Element Element.size_full(Element self)
{
	return self.width_percent(100).height_percent(100);
}

fn Element Element.width_full(Element self)
{
	return self.width_percent(100);
}

fn Element Element.height_full(Element self)
{
	return self.height_percent(100);
}

fn Element Element.center(Element self)
{
	return self.flex().items_center().justify_center();
}

alias StyleFn = fn Element(Element);

fn Element Element.style(Element self, StyleFn style)
{
	return style(self);
}
fn Element Element.font_family(Element self, String family)
{
	protocol::op_data(self, abi::OP_FONT_FAMILY, family);
	return self;
}