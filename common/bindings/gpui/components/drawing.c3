module gpui;

// Vector drawing: a drawing is a box (styled like a div: absolute, size, ...) whose children are
// paths. Path coordinates are pixels from the drawing's top-left corner, unless view_box maps them.
// Each path is filled and/or stroked as a whole, in its own colour.
//
//     gpui::drawing().absolute().left(0).top(0).size(w, h)
//         .child(gpui::path().stroke(0x34D399FF, 2).move_to(10, 10).line_to(200, 80))

fn Element drawing()
{
	return protocol::node(abi::COMPONENT_DRAWING);
}

// Maps path coordinates: (x, y, width, height) of the view box fill the drawing's bounds.
fn Element Element.view_box(Element self, float x, float y, float width, float height)
{
	protocol::op_f32x2(self, abi::OP_DRAWING_VIEW_BOX_ORIGIN, x, y);
	protocol::op_f32x2(self, abi::OP_DRAWING_VIEW_BOX_SIZE, width, height);
	return self;
}

fn Element path()
{
	return protocol::node(abi::COMPONENT_PATH);
}

fn Element Element.stroke(Element self, uint rgba, float width)
{
	protocol::op_u32(self, abi::OP_PATH_STROKE_RGBA, rgba);
	protocol::op_f32(self, abi::OP_PATH_STROKE_WIDTH_PX, width);
	return self;
}

fn Element Element.fill(Element self, uint rgba)
{
	protocol::op_u32(self, abi::OP_PATH_FILL_RGBA, rgba);
	return self;
}

// A dash pattern for the stroke: call once per entry (on, off, on, ...).
fn Element Element.dash(Element self, float length)
{
	protocol::op_f32(self, abi::OP_PATH_DASH_PX, length);
	return self;
}

fn Element Element.move_to(Element self, float x, float y)
{
	protocol::op_f32x2(self, abi::OP_PATH_MOVE_TO, x, y);
	return self;
}

fn Element Element.line_to(Element self, float x, float y)
{
	protocol::op_f32x2(self, abi::OP_PATH_LINE_TO, x, y);
	return self;
}

fn Element Element.close_path(Element self)
{
	protocol::op_none(self, abi::OP_PATH_CLOSE);
	return self;
}

fn Element Element.circle(Element self, float cx, float cy, float radius)
{
	protocol::op_f32x2(self, abi::OP_PATH_CIRCLE_CENTER, cx, cy);
	protocol::op_f32(self, abi::OP_PATH_CIRCLE_RADIUS, radius);
	return self;
}
