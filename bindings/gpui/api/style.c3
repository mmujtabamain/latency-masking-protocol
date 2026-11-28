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
fn Element Element.flex_none(Element self)
{
	return self.flex_grow(0).flex_shrink(0);
}

fn Element Element.flex_1(Element self)
{
	return self.flex_grow(1).flex_shrink(1).flex_basis_percent(0);
}

fn Element Element.left(Element self, float value)
{
	protocol::op_f32(self, abi::OP_LEFT_PX, value);
	return self;
}

fn Element Element.top(Element self, float value)
{
	protocol::op_f32(self, abi::OP_TOP_PX, value);
	return self;
}

fn Element Element.right(Element self, float value)
{
	protocol::op_f32(self, abi::OP_RIGHT_PX, value);
	return self;
}

fn Element Element.bottom(Element self, float value)
{
	protocol::op_f32(self, abi::OP_BOTTOM_PX, value);
	return self;
}