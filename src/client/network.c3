module client;

import enet;
import game;
import gpui;
import shared;
import std::core::mem;
import std::io;
import std::thread;
import std::time;
import std::time::clock;

Thread g_network;
bool g_network_running;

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
		if (status == game::ReceiveStatus.FAILED) break;
		if (status == game::ReceiveStatus.SNAPSHOT)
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
		if (status == game::ReceiveStatus.FAILED) return 1;
		if (status == game::ReceiveStatus.WAITING) continue;
		BoxState* player = game::local_box(&world);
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
