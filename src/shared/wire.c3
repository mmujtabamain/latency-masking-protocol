module shared;

import std::core::dstring;

const int MAX_CLIENTS        = 32;
const int WORLD_WIDTH        = 1000;
const int WORLD_HEIGHT       = 1000;
const int BOX_SIZE           = 42;
const int MOVE_STEP          = 7;
const int INPUT_STEP_MS      = 33;
const int MAX_INPUT_BATCH    = 256;
const long CLIENT_TIMEOUT_MS = 5000;
const String DEFAULT_HOST    = "127.0.0.1";
const int DEFAULT_PORT       = 8080;

struct BoxState
{
	int id;
	int x;
	int y;
	uint color;
}

struct WorldState
{
	int self_id;
	int count;
	BoxState[MAX_CLIENTS] boxes;
}

struct MoveInput
{
	int dx;
	int dy;
}

fn void apply_movement(int* x, int* y, MoveInput input)
{
	apply_delta(x, y, { input.dx * MOVE_STEP, input.dy * MOVE_STEP });
}

fn void apply_delta(int* x, int* y, MoveInput delta)
{
	int half = BOX_SIZE / 2;
	*x += delta.dx;
	*y += delta.dy;
	if (*x < half) *x = half;
	if (*x > WORLD_WIDTH - half) *x = WORLD_WIDTH - half;
	if (*y < half) *y = half;
	if (*y > WORLD_HEIGHT - half) *y = WORLD_HEIGHT - half;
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

fn void wire_encode_state(WorldState* state, DString* out)
{
	(void)out.appendf("%d\n", state.self_id);
	for (int i = 0; i < state.count; i++)
	{
		BoxState* box = &state.boxes[i];
		(void)out.appendf("%d %d %d %d\n", box.id, box.x, box.y, (int)box.color);
	}
}

fn bool wire_decode_state(String body, WorldState* state)
{
	String[] lines = body.tsplit("\n", 0, true);
	if (lines.len == 0) return false;

	state.self_id = lines[0].to_int() ?? -1;
	if (state.self_id < 0) return false;
	state.count = 0;

	for (int i = 1; i < (int)lines.len; i++)
	{
		String line = lines[i].trim();
		if (line.len == 0) continue;
		String[] parts = line.tsplit(" ", 0, true);
		if (parts.len != 4) return false;
		if (state.count >= MAX_CLIENTS) return false;

		BoxState* box = &state.boxes[state.count];
		box.id = parts[0].to_int() ?? -1;
		box.x = parts[1].to_int() ?? -1;
		box.y = parts[2].to_int() ?? -1;
		box.color = (uint)(parts[3].to_int() ?? 0);
		if (box.id <= 0 || box.color == 0) return false;
		state.count++;
	}
	return true;
}

fn int wire_decode_input(String body, int* id, MoveInput[] inputs, int limit = 1)
{
	String[] parts = body.tsplit(" ", 0, true);
	if (parts.len < 3 || parts.len % 2 == 0) return 0;
	sz count = (parts.len - 1) / 2;
	if (count > inputs.len || count > MAX_INPUT_BATCH) return 0;

	*id = parts[0].to_int() ?? -1;
	if (*id <= 0) return 0;
	int invalid_delta = limit + 1;
	for (sz i = 0; i < count; i++)
	{
		int dx = parts[2 * i + 1].to_int() ?? invalid_delta;
		int dy = parts[2 * i + 2].to_int() ?? invalid_delta;
		if (dx < -limit || dx > limit || dy < -limit || dy > limit) return 0;
		inputs[i] = { dx, dy };
	}
	return (int)count;
}

fn String wire_encode_input(int id, MoveInput[] inputs)
{
	if (inputs.len == 0) return string::tformat("%d 0 0", id);
	DString body = {};
	(void)body.appendf("%d", id);
	foreach (input : inputs) (void)body.appendf(" %d %d", input.dx, input.dy);
	return body.str_view();
}
