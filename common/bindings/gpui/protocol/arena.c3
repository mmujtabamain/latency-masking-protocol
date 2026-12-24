module gpui::protocol;

import gpui::abi;
import std::core::mem;

// Reusable render-owned buffers. The native host borrows these only for the duration
// of a render callback; it never frees or retains them.
abi::NodeRecord* g_nodes;
int g_node_length;
int g_node_capacity;

abi::OpRecord* g_ops;
int g_op_length;
int g_op_capacity;

abi::ChildRecord* g_children;
int g_child_length;
int g_child_capacity;

char* g_utf8;
int g_utf8_length;
int g_utf8_capacity;

uint g_generation;
ulong g_revision;
bool g_active;

fn void begin()
{
	g_node_length = 0;
	g_op_length = 0;
	g_child_length = 0;
	g_utf8_length = 0;
	g_generation++;
	if (g_generation == 0) g_generation = 1;
	g_active = true;
}

fn void dispose()
{
	mem::free(g_nodes);
	mem::free(g_ops);
	mem::free(g_children);
	mem::free(g_utf8);
	mem::free(g_seen);
	g_seen = null;
	g_seen_capacity = 0;
	g_nodes = null;
	g_ops = null;
	g_children = null;
	g_utf8 = null;
	g_node_length = 0;
	g_node_capacity = 0;
	g_op_length = 0;
	g_op_capacity = 0;
	g_child_length = 0;
	g_child_capacity = 0;
	g_utf8_length = 0;
	g_utf8_capacity = 0;
	g_active = false;
}

fn bool valid(Element element)
{
	return g_active && element.generation == g_generation && element.id < (uint)g_node_length;
}

fn void ensure_nodes(int needed)
{
	if (needed <= g_node_capacity) return;
	int capacity = g_node_capacity < 64 ? 64 : g_node_capacity;
	while (capacity < needed) capacity *= 2;
	g_nodes = (abi::NodeRecord*)mem::realloc(g_nodes, (usz)capacity * abi::NodeRecord::size);
	g_node_capacity = capacity;
}

fn void ensure_ops(int needed)
{
	if (needed <= g_op_capacity) return;
	int capacity = g_op_capacity < 64 ? 64 : g_op_capacity;
	while (capacity < needed) capacity *= 2;
	g_ops = (abi::OpRecord*)mem::realloc(g_ops, (usz)capacity * abi::OpRecord::size);
	g_op_capacity = capacity;
}

fn void ensure_children(int needed)
{
	if (needed <= g_child_capacity) return;
	int capacity = g_child_capacity < 64 ? 64 : g_child_capacity;
	while (capacity < needed) capacity *= 2;
	g_children = (abi::ChildRecord*)mem::realloc(g_children, (usz)capacity * abi::ChildRecord::size);
	g_child_capacity = capacity;
}

fn void ensure_utf8(int needed)
{
	if (needed <= g_utf8_capacity) return;
	int capacity = g_utf8_capacity < 256 ? 256 : g_utf8_capacity;
	while (capacity < needed) capacity *= 2;
	g_utf8 = (char*)mem::realloc(g_utf8, (usz)capacity);
	g_utf8_capacity = capacity;
}

fn Element node(ushort component)
{
	ensure_nodes(g_node_length + 1);
	uint id = (uint)g_node_length;
	g_nodes[id] = {
		.component = component,
		.flags = 0,
		.data_offset = (uint)g_utf8_length,
		.data_length = 0,
	};
	g_node_length++;
	return { .id = id, .generation = g_generation };
}

fn ushort component(Element element)
{
	if (!valid(element)) return 0;
	return g_nodes[element.id].component;
}

fn void set_node_data(Element element, String text)
{
	if (!valid(element)) return;
	uint offset = (uint)g_utf8_length;
	ensure_utf8(g_utf8_length + (int)text.len);
	if (text.len > 0) mem::copy(g_utf8 + offset, text.ptr, text.len);
	g_utf8_length += (int)text.len;
	abi::NodeRecord* record = &g_nodes[element.id];
	record.data_offset = offset;
	record.data_length = (uint)text.len;
}

fn String node_data(Element element)
{
	if (!valid(element)) return "";
	abi::NodeRecord* record = &g_nodes[element.id];
	if (record.data_length == 0) return "";
	char* start = g_utf8 + record.data_offset;
	return (String)start[:record.data_length];
}

fn void copy_bytes(char* buffer, int* cursor, String value)
{
	int position = *cursor;
	if (value.len > 0) mem::copy(buffer + position, value.ptr, value.len);
	position += (int)value.len;
	*cursor = position;
}

fn void set_node_data_parts(Element element, String first, String second, String third)
{
	if (!valid(element)) return;
	int total    = (int)(first.len + second.len + third.len + 2);
	char* buffer = (char*)mem::malloc(total);
	int cursor   = 0;
	copy_bytes(buffer, &cursor, first);
	buffer[cursor] = 0;
	cursor += 1;
	copy_bytes(buffer, &cursor, second);
	buffer[cursor] = 0;
	cursor += 1;
	copy_bytes(buffer, &cursor, third);
	set_node_data(element, (String)buffer[:total]);
	mem::free(buffer);
}

fn void op(Element element, ushort code, ushort value_kind, ulong a, ulong b)
{
	if (!valid(element)) return;
	ensure_ops(g_op_length + 1);
	g_ops[g_op_length] = {
		.node = element.id,
		.code = code,
		.value_kind = value_kind,
		.a = a,
		.b = b,
	};
	g_op_length++;
}

fn void op_none(Element element, ushort code)
{
	op(element, code, abi::VALUE_NONE, 0, 0);
}

fn void op_u32(Element element, ushort code, uint value)
{
	op(element, code, abi::VALUE_U32, (ulong)value, 0);
}

fn void op_callback(Element element, ushort code, ulong callback_id)
{
	op(element, code, abi::VALUE_CALLBACK, callback_id, 0);
}

fn void op_f32(Element element, ushort code, float value)
{
	op(element, code, abi::VALUE_F32, (ulong)bitcast(value, uint), 0);
}

fn void op_f32x2(Element element, ushort code, float x, float y)
{
	ulong a = (ulong)bitcast(x, uint) | ((ulong)bitcast(y, uint) << 32);
	op(element, code, abi::VALUE_F32X2, a, 0);
}

fn void op_data(Element element, ushort code, String text)
{
	if (!valid(element)) return;
	uint offset = (uint)g_utf8_length;
	ensure_utf8(g_utf8_length + (int)text.len);
	if (text.len > 0) mem::copy(g_utf8 + offset, text.ptr, text.len);
	g_utf8_length += (int)text.len;
	op(element, code, abi::VALUE_DATA, (ulong)offset, (ulong)text.len);
}

fn void append_child(Element parent, Element child)
{
	if (!valid(parent) || !valid(child)) return;
	ensure_children(g_child_length + 1);
	g_children[g_child_length] = { .parent = parent.id, .child = child.id };
	g_child_length++;
}

// Nodes of this frame that are neither `root` nor anybody's child. The host rejects a frame that
// holds any (status -13: an element was built and then not attached, e.g. a panel built while
// hidden). Writes the first one's index to `first` when given.
char* g_seen;
int g_seen_capacity;

fn int detached(uint root, uint* first = null)
{
	if (g_seen_capacity < g_node_length)
	{
		g_seen = mem::realloc(g_seen, (usz)g_node_length);
		g_seen_capacity = g_node_length;
	}
	if (g_node_length) mem::set(g_seen, 0, (usz)g_node_length);
	for (int c = 0; c < g_child_length; c++)
	{
		uint child = g_children[c].child;
		if (child < (uint)g_node_length) g_seen[child] = 1;
	}
	int count;
	for (uint id = 0; id < (uint)g_node_length; id++)
	{
		if (id == root || g_seen[id]) continue;
		if (!count && first) *first = id;
		count++;
	}
	return count;
}

fn void finalize(abi::RenderArena* arena, ulong* revision)
{
	arena.nodes = g_nodes;
	arena.node_length = g_node_length;
	arena.node_capacity = g_node_capacity;

	arena.ops = g_ops;
	arena.op_length = g_op_length;
	arena.op_capacity = g_op_capacity;

	arena.children = g_children;
	arena.child_length = g_child_length;
	arena.child_capacity = g_child_capacity;

	arena.utf8 = g_utf8;
	arena.utf8_length = g_utf8_length;
	arena.utf8_capacity = g_utf8_capacity;

	arena.generation = g_generation;
	arena.flags = 0;
	arena.required_node_capacity = 0;
	arena.required_op_capacity = 0;
	arena.required_child_capacity = 0;
	arena.required_utf8_capacity = 0;

	g_revision++;
	*revision = g_revision;
	g_active = false;
}