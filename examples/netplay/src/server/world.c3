module server;

import gpui;
import shared;
import std::core::mem;
import std::thread;
import std::time;

struct Player
{
	BoxState box;
	Clock joined_at;
	Commands commands;
	bool moving;
	ulong session;
	int cell;          // spatial mode: the cell the server last derived, or -1
	bool interests;    // spatial memberships have been assigned
}

// Only the ENet service thread owns players. The GUI reads a published copy.
Player[shared::MAX_CLIENTS] g_players;
int g_next_id = 1;
double g_consume_wait;
Mutex g_map_mutex;
WorldState g_map;

fn void world_snapshot(WorldState* state)
{
	g_map_mutex.lock()!!;
	*state = g_map;
	g_map_mutex.unlock();
}

fn void join_player(int slot, Clock now)
{
	Player* player = &g_players[slot];
	*player = {};
	int id = g_next_id++;
	player.box = { .id = id, .x = (float)(70 + slot % 8 * 105), .y = (float)(80 + slot / 8 * 110), .color = shared::box_color(id) };
	player.joined_at = now + time::ms(mem::@atomic_load(g_processing_delay_ms));
	g_trace.event(shared::clock_us(now), "join", "\"id\":%d,\"slot\":%d", id, slot);
}

fn WorldState advance_world(Clock now)
{
	WorldState state;
	foreach (&player : g_players)
	{
		if (!player.box.id || now < player.joined_at) continue;
		MoveInput input = player.commands.consume(now);
		bool moving = input.dx || input.dy;
		if (moving && !player.moving)
		{
			g_trace.event(shared::clock_us(now), "apply", "\"id\":%d,\"seq\":%d", player.box.id, player.commands.applied);
		}
		player.moving = moving;
		player.box.coverage = player.commands.applied;
		g_consume_wait += 0.01 * (player.commands.wait_us - g_consume_wait);
		Position position = shared::simulate({ player.box.x, player.box.y }, input);
		player.box.x = position.x;
		player.box.y = position.y;
		state.boxes[state.count++] = player.box;
	}
	if (!g_headless)
	{
		g_map_mutex.lock()!!;
		bool changed = !mem::equals(&g_map, &state, WorldState::size);
		if (changed) g_map = state;
		g_map_mutex.unlock();
		if (changed) (void)gpui::notify();
	}
	return state;
}
