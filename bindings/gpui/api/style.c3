module gpui;

// Sizing -------------------------------------------------------------------

fn Element Element.width(Element self, float value)
{
	protocol::op_f32(self, abi::OP_WIDTH_PX, value);
	return self;
}

fn Element Element.height(Element self, float value)
{
	protocol::op_f32(self, abi::OP_HEIGHT_PX, value);
	return self;
}

fn Element Element.size(Element self, float width, float height)
{
	return self.width(width).height(height);
}

fn Element Element.width_percent(Element self, float value)
{
	protocol::op_f32(self, abi::OP_WIDTH_PERCENT, value);
	return self;
}

fn Element Element.height_percent(Element self, float value)
{
	protocol::op_f32(self, abi::OP_HEIGHT_PERCENT, value);
	return self;
}

fn Element Element.size_full(Element self)
{
	return self.width_percent(100).height_percent(100);
}

fn Element Element.min_width(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MIN_WIDTH_PX, value);
	return self;
}

fn Element Element.max_width(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MAX_WIDTH_PX, value);
	return self;
}

fn Element Element.min_height(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MIN_HEIGHT_PX, value);
	return self;
}

fn Element Element.max_height(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MAX_HEIGHT_PX, value);
	return self;
}

fn Element Element.min_width_percent(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MIN_WIDTH_PERCENT, value);
	return self;
}

fn Element Element.max_width_percent(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MAX_WIDTH_PERCENT, value);
	return self;
}

fn Element Element.min_height_percent(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MIN_HEIGHT_PERCENT, value);
	return self;
}

fn Element Element.max_height_percent(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MAX_HEIGHT_PERCENT, value);
	return self;
}

// Flexbox ------------------------------------------------------------------

fn Element Element.flex(Element self)
{
	protocol::op_none(self, abi::OP_FLEX);
	return self;
}

fn Element Element.flex_row(Element self)
{
	protocol::op_none(self, abi::OP_FLEX);
	return self;
}

fn Element Element.flex_col(Element self)
{
	protocol::op_none(self, abi::OP_V_STACK);
	return self;
}

fn Element Element.flex_grow(Element self, float value)
{
	protocol::op_f32(self, abi::OP_FLEX_GROW, value);
	return self;
}

fn Element Element.flex_shrink(Element self, float value)
{
	protocol::op_f32(self, abi::OP_FLEX_SHRINK, value);
	return self;
}

fn Element Element.items_center(Element self)
{
	protocol::op_none(self, abi::OP_ITEMS_CENTER);
	return self;
}

fn Element Element.items_start(Element self)
{
	protocol::op_none(self, abi::OP_ITEMS_START);
	return self;
}

fn Element Element.items_end(Element self)
{
	protocol::op_none(self, abi::OP_ITEMS_END);
	return self;
}

fn Element Element.items_stretch(Element self)
{
	protocol::op_none(self, abi::OP_ITEMS_STRETCH);
	return self;
}

fn Element Element.items_baseline(Element self)
{
	protocol::op_none(self, abi::OP_ITEMS_BASELINE);
	return self;
}

fn Element Element.justify_center(Element self)
{
	protocol::op_none(self, abi::OP_JUSTIFY_CENTER);
	return self;
}

fn Element Element.justify_start(Element self)
{
	protocol::op_none(self, abi::OP_JUSTIFY_START);
	return self;
}

fn Element Element.justify_end(Element self)
{
	protocol::op_none(self, abi::OP_JUSTIFY_END);
	return self;
}

fn Element Element.justify_between(Element self)
{
	protocol::op_none(self, abi::OP_JUSTIFY_BETWEEN);
	return self;
}

fn Element Element.center(Element self)
{
	return self.flex().items_center().justify_center();
}

// Spacing ------------------------------------------------------------------

fn Element Element.gap(Element self, float value)
{
	protocol::op_f32(self, abi::OP_GAP_PX, value);
	return self;
}

fn Element Element.gap_x(Element self, float value)
{
	protocol::op_f32(self, abi::OP_GAP_X_PX, value);
	return self;
}

fn Element Element.gap_y(Element self, float value)
{
	protocol::op_f32(self, abi::OP_GAP_Y_PX, value);
	return self;
}

fn Element Element.padding(Element self, float value)
{
	protocol::op_f32(self, abi::OP_PADDING_PX, value);
	return self;
}

fn Element Element.padding_x(Element self, float value)
{
	protocol::op_f32(self, abi::OP_PADDING_X_PX, value);
	return self;
}

fn Element Element.padding_y(Element self, float value)
{
	protocol::op_f32(self, abi::OP_PADDING_Y_PX, value);
	return self;
}

fn Element Element.padding_top(Element self, float value)
{
	protocol::op_f32(self, abi::OP_PADDING_TOP_PX, value);
	return self;
}

fn Element Element.padding_bottom(Element self, float value)
{
	protocol::op_f32(self, abi::OP_PADDING_BOTTOM_PX, value);
	return self;
}

fn Element Element.padding_left(Element self, float value)
{
	protocol::op_f32(self, abi::OP_PADDING_LEFT_PX, value);
	return self;
}

fn Element Element.padding_right(Element self, float value)
{
	protocol::op_f32(self, abi::OP_PADDING_RIGHT_PX, value);
	return self;
}

fn Element Element.margin(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MARGIN_PX, value);
	return self;
}

fn Element Element.margin_x(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MARGIN_X_PX, value);
	return self;
}

fn Element Element.margin_y(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MARGIN_Y_PX, value);
	return self;
}

fn Element Element.margin_top(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MARGIN_TOP_PX, value);
	return self;
}

fn Element Element.margin_bottom(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MARGIN_BOTTOM_PX, value);
	return self;
}

fn Element Element.margin_left(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MARGIN_LEFT_PX, value);
	return self;
}

fn Element Element.margin_right(Element self, float value)
{
	protocol::op_f32(self, abi::OP_MARGIN_RIGHT_PX, value);
	return self;
}

// Appearance ---------------------------------------------------------------

fn Element Element.bg(Element self, uint color)
{
	protocol::op_u32(self, abi::OP_BACKGROUND_RGBA, color);
	return self;
}

fn Element Element.text_color(Element self, uint color)
{
	protocol::op_u32(self, abi::OP_TEXT_RGBA, color);
	return self;
}

fn Element Element.border(Element self, float width)
{
	protocol::op_f32(self, abi::OP_BORDER_WIDTH_PX, width);
	return self;
}

fn Element Element.border_color(Element self, uint color)
{
	protocol::op_u32(self, abi::OP_BORDER_RGBA, color);
	return self;
}

fn Element Element.rounded(Element self, float radius)
{
	protocol::op_f32(self, abi::OP_RADIUS_PX, radius);
	return self;
}

fn Element Element.rounded_tl(Element self, float radius)
{
	protocol::op_f32(self, abi::OP_RADIUS_TOP_LEFT_PX, radius);
	return self;
}

fn Element Element.rounded_tr(Element self, float radius)
{
	protocol::op_f32(self, abi::OP_RADIUS_TOP_RIGHT_PX, radius);
	return self;
}

fn Element Element.rounded_bl(Element self, float radius)
{
	protocol::op_f32(self, abi::OP_RADIUS_BOTTOM_LEFT_PX, radius);
	return self;
}

fn Element Element.rounded_br(Element self, float radius)
{
	protocol::op_f32(self, abi::OP_RADIUS_BOTTOM_RIGHT_PX, radius);
	return self;
}

fn Element Element.opacity(Element self, float value)
{
	protocol::op_f32(self, abi::OP_OPACITY, value);
	return self;
}

fn Element Element.overflow_hidden(Element self)
{
	protocol::op_none(self, abi::OP_OVERFLOW_HIDDEN);
	return self;
}

fn Element Element.absolute(Element self)
{
	protocol::op_none(self, abi::OP_ABSOLUTE);
	return self;
}

fn Element Element.relative(Element self)
{
	protocol::op_none(self, abi::OP_RELATIVE);
	return self;
}

// Typography ---------------------------------------------------------------

fn Element Element.text_size(Element self, float value)
{
	protocol::op_f32(self, abi::OP_FONT_SIZE_PX, value);
	return self;
}

fn Element Element.text_weight(Element self, float value)
{
	protocol::op_f32(self, abi::OP_FONT_WEIGHT, value);
	return self;
}