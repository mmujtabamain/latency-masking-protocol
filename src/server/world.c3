module server;

import shared;
import std::thread;
import std::time;

struct Client
{
	bool active;
	int id;
	int x;
	int y;
	uint color;
	Time last_seen;
}

struct World
{
	Client[shared::MAX_CLIENTS] clients;
	int next_id;
}

World g_world;
Mutex g_world_mutex;

fn void world_init()
{
	g_world.next_id = 1;
	for (int i = 0; i < shared::MAX_CLIENTS; i++) g_world.clients[i].active = false;
	g_world_mutex.init()!!;
}

fn void spawn_position(int slot, int* x, int* y)
{
	int column = slot % 8;
	int row    = slot / 8;
	*x = 70 + column * 105;
	*y = 80 + row * 110;
}

fn void expire_locked(Time now)
{
	for (int i = 0; i < shared::MAX_CLIENTS; i++)
	{
		Client* client = &g_world.clients[i];
		if (!client.active) continue;
		if (now - client.last_seen > (time::Duration)(shared::CLIENT_TIMEOUT_MS * 1000)) client.active = false;
	}
}

fn void snapshot_locked(WorldState* state)
{
	state.count = 0;
	for (int i = 0; i < shared::MAX_CLIENTS; i++)
	{
		Client* client = &g_world.clients[i];
		if (!client.active) continue;
		BoxState* box = &state.boxes[state.count++];
		box.id = client.id;
		box.x = client.x;
		box.y = client.y;
		box.color = client.color;
	}
}

fn int join_locked(WorldState* state)
{
	Time now = time::now();
	expire_locked(now);

	int slot = -1;
	for (int i = 0; i < shared::MAX_CLIENTS; i++)
	{
		if (!g_world.clients[i].active)
		{
			slot = i;
			break;
		}
	}
	if (slot < 0)
	{
		state.self_id = 0;
		snapshot_locked(state);
		return 0;
	}

	Client* client = &g_world.clients[slot];
	client.active = true;
	client.id = g_world.next_id++;
	if (g_world.next_id > 1_000_000) g_world.next_id = 1;
	spawn_position(slot, &client.x, &client.y);
	client.color = shared::box_color(client.id);
	client.last_seen = now;

	state.self_id = client.id;
	snapshot_locked(state);
	return client.id;
}

fn bool input_locked(int id, int dx, int dy, WorldState* state)
{
	Time now = time::now();
	expire_locked(now);

	Client* client = null;
	for (int i = 0; i < shared::MAX_CLIENTS; i++)
	{
		if (g_world.clients[i].active && g_world.clients[i].id == id)
		{
			client = &g_world.clients[i];
			break;
		}
	}
	if (!client)
	{
		state.self_id = 0;
		snapshot_locked(state);
		return false;
	}

	client.last_seen = now;
	client.x += dx * shared::MOVE_STEP;
	client.y += dy * shared::MOVE_STEP;
	int half = shared::BOX_SIZE / 2;
	if (client.x < half) client.x = half;
	if (client.x > shared::WORLD_WIDTH - half) client.x = shared::WORLD_WIDTH - half;
	if (client.y < half) client.y = half;
	if (client.y > shared::WORLD_HEIGHT - half) client.y = shared::WORLD_HEIGHT - half;

	state.self_id = client.id;
	snapshot_locked(state);
	return true;
}

fn void leave_locked(int id)
{
	for (int i = 0; i < shared::MAX_CLIENTS; i++)
	{
		Client* client = &g_world.clients[i];
		if (client.active && client.id == id) client.active = false;
	}
}

fn int world_join(WorldState* state)
{
	g_world_mutex.lock()!!;
	defer g_world_mutex.unlock();
	return join_locked(state);
}

fn bool world_input(int id, int dx, int dy, WorldState* state)
{
	g_world_mutex.lock()!!;
	defer g_world_mutex.unlock();
	return input_locked(id, dx, dy, state);
}

fn void world_leave(int id)
{
	g_world_mutex.lock()!!;
	defer g_world_mutex.unlock();
	leave_locked(id);
}

fn void world_snapshot(WorldState* state)
{
	g_world_mutex.lock()!!;
	defer g_world_mutex.unlock();
	expire_locked(time::now());
	state.self_id = 0;
	snapshot_locked(state);
}
