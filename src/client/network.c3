module client;

import enet;
import gpui;
import shared;
import std::core::mem;
import std::io;
import std::thread;
import std::time;
import std::time::clock;

Thread g_network;
bool g_network_running;

struct Connection
{
	enet::Host host;
	int id;
	long sent;
	long applied;
	long tick;
	Clock deadline;
}

fn bool Connection.open(Connection* self, String name, int port)
{
	self.deadline = clock::now() + time::ms(shared::CLIENT_TIMEOUT_MS);
	return self.host.open(name, port, 1, shared::CHANNELS, false, shared::PROTOCOL_VERSION);
}

fn void Connection.close(Connection* self)
{
	self.host.drop(0);
	self.host.close();
}

fn bool Connection.send(Connection* self, long sequence, MoveInput[] inputs)
{
	char[shared::INPUT_HEADER + shared::INPUT_HISTORY] bytes;
	int count = shared::encode_inputs(sequence, inputs, bytes[..]);
	if (!count || !self.host.send(0, shared::INPUT_CHANNEL, bytes[:count], false)) return false;
	self.sent = sequence;
	self.host.flush();
	return true;
}

enum ReceiveStatus
{
	WAITING,
	SNAPSHOT,
	FAILED,
}

fn ReceiveStatus Connection.receive(Connection* self, WorldState* world)
{
	enet::Event event;
	int kind = self.host.poll(&event, 2);
	if (kind < 0 || kind == enet::DISCONNECT || clock::now() > self.deadline) return ReceiveStatus.FAILED;
	if (kind != enet::RECEIVE) return ReceiveStatus.WAITING;
	long ack;
	if (event.channel != shared::SNAPSHOT_CHANNEL ||
		!shared::decode_snapshot(event.bytes[:event.data], world, &ack) ||
		(self.id && self.id != world.self_id) || ack < self.applied || ack > self.sent) return ReceiveStatus.FAILED;
	if (world.tick <= self.tick) return ReceiveStatus.WAITING;
	self.tick = world.tick;
	self.id = world.self_id;
	self.applied = ack;
	self.deadline = clock::now() + time::ms(shared::CLIENT_TIMEOUT_MS);
	return ReceiveStatus.SNAPSHOT;
}

fn int network_thread(void* argument)
{
	WorkerArg* arg = (WorkerArg*)argument;
	uint attempt = arg.attempt;
	mem::free(arg);
	Clock start = clock::now() + time::ms(mem::@atomic_load(g_sending_delay_ms));
	while (clock::now() < start)
	{
		if (!attempt_is_current(attempt)) return 0;
		(void)thread::sleep_ms(4);
	}

	Connection connection;
	if (!connection.open((String)g_connect_host[:g_connect_host_length], g_connect_port))
	{
		set_error("Could not connect to the server.", attempt);
		return 0;
	}
	defer connection.close();
	Clock next = {};
	while (attempt_is_current(attempt))
	{
		WorldState world;
		ReceiveStatus status = connection.receive(&world);
		if (status == ReceiveStatus.FAILED) break;
		if (status == ReceiveStatus.SNAPSHOT)
		{
			if (!set_world(&world, attempt, connection.applied)) return 0;
			if (!next)
			{
				io::eprintfn("Joined ENet world as player %d", world.self_id);
				next = clock::now();
			}
		}
		if (!connection.id) continue;
		Clock now = clock::now();
		MoveInput[shared::INPUT_HISTORY] inputs;
		long newest;
		g_state_mutex.lock()!!;
		bool sampled = now >= next;
		if (now - next > 4 * shared::TICK) next = now;
		while (now >= next)
		{
			int delay = mem::@atomic_load(g_sending_delay_ms);
			if (!g_prediction.push(input_direction(g_held), next + time::ms(delay)))
			{
				g_state_mutex.unlock();
				set_error("Input history exhausted. Reconnect to synchronize.", attempt);
				return 1;
			}
			next = next + shared::TICK;
		}
		int count = g_prediction.batch(connection.sent, now, inputs[..], &newest);
		g_state_mutex.unlock();
		if (sampled) (void)gpui::notify();
		if (count && !connection.send(newest, inputs[:count])) break;
	}
	set_error(connection.id ? "Connection to the server was lost." : "Could not join the server.", attempt);
	return 0;
}

// Release verification exercises the same transport, codec and acknowledgement path as the GUI.
fn int probe(String name, int port)
{
	Connection connection;
	if (!connection.open(name, port)) return 1;
	defer connection.close();
	Clock deadline = clock::now() + time::sec(8);
	float initial_x;
	while (clock::now() < deadline)
	{
		WorldState world;
		ReceiveStatus status = connection.receive(&world);
		if (status == ReceiveStatus.FAILED) return 1;
		if (status == ReceiveStatus.WAITING) continue;
		BoxState* player = local_box(&world);
		if (connection.applied < 2)
		{
			if (!connection.sent) initial_x = player.x;
			MoveInput[2] inputs = { { 1, 0 }, { 1, 0 } };
			if (!connection.send(2, inputs[..])) return 1;
		}
		else
		{
			if (player.x != initial_x + 7) return 1;
			io::printfn("ENet player %d moved from %f to %f (%d players)", player.id, initial_x, player.x, world.count);
			return 0;
		}
	}
	return 1;
}
