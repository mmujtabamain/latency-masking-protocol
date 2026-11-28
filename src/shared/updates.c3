module shared;

import std::core::dstring;

const int CHECKPOINT_MS = 10_000;
const int MAX_QUEUED_DELTAS = 512;

fn int wire_decode_motion(String body, int* id, MoveInput[] deltas)
{
	int heartbeat = body.to_int() ?? 0;
	if (heartbeat > 0)
	{
		*id = heartbeat;
		return 0;
	}
	int count = wire_decode_input(body, id, deltas, MOVE_STEP);
	return count > 0 ? count : -1;
}

fn int WorldState.box_index(WorldState* self, int id)
{
	for (int i = 0; i < self.count; i++)
	{
		if (self.boxes[i].id == id) return i;
	}
	return -1;
}

fn void wire_encode_update(WorldState* world, WorldState* previous, long acknowledged, bool checkpoint, DString* out)
{
	(void)out.appendf("%s %d %d\n", checkpoint ? "S" : "D", world.self_id, acknowledged);
	if (!checkpoint)
	{
		foreach (&box : previous.boxes[:previous.count])
		{
			if (world.box_index(box.id) < 0) (void)out.appendf("- %d\n", box.id);
		}
	}
	foreach (&box : world.boxes[:world.count])
	{
		int old_index = checkpoint ? -1 : previous.box_index(box.id);
		if (old_index < 0)
		{
			(void)out.appendf("+ %d %d %d %d\n", box.id, box.x, box.y, (int)box.color);
			continue;
		}
		BoxState* old = &previous.boxes[old_index];
		int dx = box.x - old.x;
		int dy = box.y - old.y;
		if (dx != 0 || dy != 0) (void)out.appendf("M %d %d %d\n", box.id, dx, dy);
	}
}

fn bool wire_decode_update(String body, WorldState* world, long* acknowledged)
{
	String[] lines = body.tsplit("\n", 0, true);
	if (lines.len == 0) return false;
	String[] header = lines[0].tsplit(" ", 0, true);
	if (header.len != 3 || (header[0] != "D" && header[0] != "S")) return false;
	int id = header[1].to_int() ?? -1;
	long ack = header[2].to_long() ?? -1;
	if (id <= 0 || id != world.self_id || ack < 0) return false;

	WorldState result = *world;
	if (header[0] == "S") result.count = 0;
	for (sz i = 1; i < lines.len; i++)
	{
		if (lines[i].len == 0) continue;
		String[] parts = lines[i].tsplit(" ", 0, true);
		if (parts.len < 2) return false;
		int player_id = parts[1].to_int() ?? -1;
		if (player_id <= 0) return false;
		int index = result.box_index(player_id);
		switch (parts[0])
		{
			case "+":
				if (parts.len != 5 || index >= 0 || result.count >= MAX_CLIENTS) return false;
				int x = parts[2].to_int() ?? -1;
				int y = parts[3].to_int() ?? -1;
				uint color = (uint)(parts[4].to_int() ?? 0);
				if (!valid_position(x, y) || color == 0) return false;
				result.boxes[result.count++] = { player_id, x, y, color };
			case "-":
				if (parts.len != 2 || index < 0 || header[0] == "S") return false;
				result.boxes[index] = result.boxes[--result.count];
			case "M":
				if (parts.len != 4 || index < 0 || header[0] == "S") return false;
				int dx = parts[2].to_int() ?? int::max;
				int dy = parts[3].to_int() ?? int::max;
				if (dx < -WORLD_WIDTH || dx > WORLD_WIDTH || dy < -WORLD_HEIGHT || dy > WORLD_HEIGHT) return false;
				BoxState* box = &result.boxes[index];
				if (!valid_position(box.x + dx, box.y + dy)) return false;
				box.x += dx;
				box.y += dy;
			default:
				return false;
		}
	}
	if (result.box_index(id) < 0) return false;
	*world = result;
	*acknowledged = ack;
	return true;
}

fn bool valid_position(int x, int y)
{
	int half = BOX_SIZE / 2;
	return x >= half && x <= WORLD_WIDTH - half && y >= half && y <= WORLD_HEIGHT - half;
}
