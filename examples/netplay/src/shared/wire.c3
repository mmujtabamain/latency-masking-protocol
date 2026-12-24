module shared;

import std::core::bitorder;

const int MAX_CLIENTS        = 32;
const int WORLD_WIDTH        = 1000;
const int WORLD_HEIGHT       = 1000;
const int BOX_SIZE           = 42;
const long CLIENT_TIMEOUT_MS = 5000;
const String DEFAULT_HOST    = "127.0.0.1";
const int DEFAULT_PORT       = 8080;

struct BoxState
{
	int id;
	float x;
	float y;
	uint color;
	long coverage; // consumed-through sequence: every earlier command of this player is settled
}

struct WorldState
{
	long tick;
	int self_id;
	int count;
	BoxState[MAX_CLIENTS] boxes;
}

struct MoveInput
{
	int dx;
	int dy;
}

fn uint box_color(int id)
{
	switch (id % 8)
	{
		case 0: return 0x3B82F6FF;
		case 1: return 0x22C55EFF;
		case 2: return 0xF59E0BFF;
		case 3: return 0xEF4444FF;
		case 4: return 0xA855F7FF;
		case 5: return 0x06B6D4FF;
		case 6: return 0xEC4899FF;
		default: return 0x84CC16FF;
	}
}

// ENet connect data identifies the protocol. Wire version 3 has five channels: the two dedicated
// movement channels below, then LMP previews (2), control (3) and generic events (4).
const uint PROTOCOL_VERSION = 0x4c4d5003;
const int INPUT_CHANNEL = 0;
const int SNAPSHOT_CHANNEL = 1;
const int CHANNELS = 5;
const int INPUT_HISTORY = 6;
const int INPUT_HEADER = 8;
const int SNAPSHOT_HEADER = 12;
const int BOX_BYTES = 16;

// LMP streams and groups of the demo. Movement is one COVERED stream per player session, published
// in the global group (and, with spatial interests, in the player's current cell group).
const ulong MOVEMENT_STREAM = 1;
const ulong GLOBAL_GROUP = 1;
const ulong LIST_STREAM = 2;
const ulong LIST_GROUP = 2;
const ulong CELL_GROUP_BASE = 100;
const int CELL_SIZE = 200;
const int CELLS_PER_SIDE = WORLD_WIDTH / CELL_SIZE;
const int CELLS = CELLS_PER_SIDE * CELLS_PER_SIDE;

// The cell of a box center, clamped to the grid.
fn int cell_of(float x, float y)
{
	int cx = (int)x / CELL_SIZE;
	int cy = (int)y / CELL_SIZE;
	if (cx < 0) cx = 0;
	if (cy < 0) cy = 0;
	if (cx >= CELLS_PER_SIDE) cx = CELLS_PER_SIDE - 1;
	if (cy >= CELLS_PER_SIDE) cy = CELLS_PER_SIDE - 1;
	return cy * CELLS_PER_SIDE + cx;
}

fn ulong cell_group(int cell) => CELL_GROUP_BASE + (ulong)cell;

fn bool cells_adjacent(int a, int b)
{
	int dx = a % CELLS_PER_SIDE - b % CELLS_PER_SIDE;
	int dy = a / CELLS_PER_SIDE - b / CELLS_PER_SIDE;
	return dx >= -1 && dx <= 1 && dy >= -1 && dy <= 1;
}

// The cell and its up to eight neighbours, clipped at the edges; returns the count.
fn int neighbourhood(int cell, int[] out)
{
	int n;
	for (int c = 0; c < CELLS; c++)
	{
		if (cells_adjacent(cell, c) && n < out.len) out[n++] = c;
	}
	return n;
}

fn int direction_code(MoveInput direction) => (direction.dx + 1) * 3 + direction.dy + 1;

fn MoveInput direction_of(int code) => { code / 3 - 1, code % 3 - 1 };
const int MAX_SNAPSHOT = SNAPSHOT_HEADER + MAX_CLIENTS * BOX_BYTES;

fn int WorldState.box_index(WorldState* self, int id)
{
	for (int i = 0; i < self.count; i++) if (self.boxes[i].id == id) return i;
	return -1;
}

// The header identifies the last command. Earlier bytes cover consecutive prior ticks.
fn int encode_inputs(long sequence, MoveInput[] inputs, char[] out)
{
	if (!inputs.len || inputs.len > INPUT_HISTORY || sequence < (long)inputs.len || inputs.len + INPUT_HEADER > out.len) return 0;
	bitorder::store_be(out.ptr, sequence);
	foreach (i, input : inputs)
	{
		if (input.dx < -1 || input.dx > 1 || input.dy < -1 || input.dy > 1) return 0;
		out[INPUT_HEADER + i] = (char)((input.dx + 1) * 3 + input.dy + 1);
	}
	return INPUT_HEADER + (int)inputs.len;
}

fn int decode_inputs(char[] bytes, MoveInput[] out, long* sequence)
{
	if (bytes.len <= INPUT_HEADER || bytes.len > INPUT_HEADER + INPUT_HISTORY) return 0;
	int count = (int)bytes.len - INPUT_HEADER;
	if (count > out.len) return 0;
	*sequence = bitorder::load_be((long*)bytes.ptr);
	if (*sequence < count) return 0;
	foreach (i, value : bytes[INPUT_HEADER..])
	{
		if (value > 8) return 0;
		out[i] = { (int)value / 3 - 1, (int)value % 3 - 1 };
	}
	return count;
}

// Absolute snapshots are independent: recipient u32, server tick u64, then per player its ID u32,
// x and y u16 at SUBPIXELS precision and its consumed-through sequence u64. Each record is the
// checkpoint of that player's COVERED movement stream. Color is derived from the player ID.
fn int encode_snapshot(WorldState* world, char[] out)
{
	int size = SNAPSHOT_HEADER + world.count * BOX_BYTES;
	if (world.count < 1 || world.count > MAX_CLIENTS || size > out.len) return 0;
	bitorder::store_be(out.ptr, world.self_id);
	bitorder::store_be(&out[4], world.tick);
	foreach (i, box : world.boxes[:world.count])
	{
		int offset = SNAPSHOT_HEADER + (int)i * BOX_BYTES;
		bitorder::store_be(&out[offset], box.id);
		bitorder::store_be(&out[offset + 4], (ushort)(box.x * SUBPIXELS));
		bitorder::store_be(&out[offset + 6], (ushort)(box.y * SUBPIXELS));
		bitorder::store_be(&out[offset + 8], box.coverage);
	}
	return size;
}

fn bool decode_snapshot(char[] bytes, WorldState* world, long* applied)
{
	if (bytes.len < SNAPSHOT_HEADER || bytes.len > MAX_SNAPSHOT || (bytes.len - SNAPSHOT_HEADER) % BOX_BYTES != 0) return false;
	WorldState next;
	next.self_id = bitorder::load_be((int*)bytes.ptr);
	next.tick = bitorder::load_be((long*)&bytes[4]);
	if (next.tick <= 0 || next.self_id <= 0) return false;
	for (usz offset = SNAPSHOT_HEADER; offset < bytes.len; offset += BOX_BYTES)
	{
		int id = bitorder::load_be((int*)&bytes[offset]);
		float x = (float)bitorder::load_be((ushort*)&bytes[offset + 4]) / SUBPIXELS;
		float y = (float)bitorder::load_be((ushort*)&bytes[offset + 6]) / SUBPIXELS;
		long coverage = bitorder::load_be((long*)&bytes[offset + 8]);
		float half = BOX_SIZE / 2;
		if (id <= 0 || next.box_index(id) >= 0 || x < half || x > WORLD_WIDTH - half || y < half || y > WORLD_HEIGHT - half) return false;
		if (coverage < 0) return false;
		next.boxes[next.count++] = { id, x, y, box_color(id), coverage };
	}
	int self_index = next.box_index(next.self_id);
	if (self_index < 0) return false;
	*world = next;
	// The local acknowledgement is the recipient's own record.
	*applied = next.boxes[self_index].coverage;
	return true;
}
