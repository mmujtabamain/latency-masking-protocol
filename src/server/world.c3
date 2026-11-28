module server;

import shared;
import std::thread;
import std::time;
import std::time::clock;

struct ScheduledDelta
{
	MoveInput delta;
	Clock due;
}

struct Client
{
	bool active;
	int id;
	int x;
	int y;
	uint color;
	Time last_seen;
	ScheduledDelta[shared::MAX_QUEUED_DELTAS] queued;
	int queue_head;
	int queue_count;
	long applied;
	Clock next_delta_due;
}

struct World
{
	Client[shared::MAX_CLIENTS] clients;
	int next_id;
}

World g_world;
Mutex g_world_mutex;

fn void advance_motion_locked(Clock now)
{
	foreach (&client : g_world.clients)
	{
		if (!client.active) continue;
		while (client.queue_count > 0)
		{
			ScheduledDelta next = client.queued[client.queue_head];
			if (next.due > now) break;
			shared::apply_delta(&client.x, &client.y, next.delta);
			client.queue_head = (client.queue_head + 1) % shared::MAX_QUEUED_DELTAS;
			client.queue_count--;
			client.applied++;
		}
	}
}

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
	client.queue_head = 0;
	client.queue_count = 0;
	client.applied = 0;
	client.next_delta_due = (Clock)0;
	client.id = g_world.next_id++;
	if (g_world.next_id > 1_000_000) g_world.next_id = 1;
	spawn_position(slot, &client.x, &client.y);
	client.color = shared::box_color(client.id);
	client.last_seen = now;

	state.self_id = client.id;
	snapshot_locked(state);
	return client.id;
}

fn bool input_locked(int id, MoveInput[] inputs, WorldState* state)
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
	foreach (input : inputs) shared::apply_movement(&client.x, &client.y, input);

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
	advance_motion_locked(clock::now());
	return join_locked(state);
}

fn bool world_input(int id, MoveInput[] inputs, WorldState* state)
{
	g_world_mutex.lock()!!;
	defer g_world_mutex.unlock();
	advance_motion_locked(clock::now());
	return input_locked(id, inputs, state);
}

fn int world_motion(int id, MoveInput[] deltas, int delay_ms, WorldState* state, long* applied)
{
	g_world_mutex.lock()!!;
	defer g_world_mutex.unlock();
	Time seen = time::now();
	Clock now = clock::now();
	expire_locked(seen);
	advance_motion_locked(now);

	foreach (&client : g_world.clients)
	{
		if (!client.active || client.id != id) continue;
		client.last_seen = seen;
		if ((int)deltas.len > shared::MAX_QUEUED_DELTAS - client.queue_count) return 503;

		Clock due = now + time::ms(delay_ms);
		int tail = (client.queue_head + client.queue_count) % shared::MAX_QUEUED_DELTAS;
		// Retain the input order and pace even when network jitter bunches multiple steps.
		if (due < client.next_delta_due) due = client.next_delta_due;
		foreach (delta : deltas)
		{
			client.queued[tail] = { delta, due };
			tail = (tail + 1) % shared::MAX_QUEUED_DELTAS;
			client.queue_count++;
			client.next_delta_due = due + time::ms(shared::INPUT_STEP_MS * 3 / 4);
			due = due + time::ms(shared::INPUT_STEP_MS);
		}
		advance_motion_locked(now);
		state.self_id = id;
		snapshot_locked(state);
		*applied = client.applied;
		return 200;
	}
	return 404;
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
	advance_motion_locked(clock::now());
	state.self_id = 0;
	snapshot_locked(state);
}
