module server;

import enet;
import shared;
import std::core::mem;
import std::io;
import std::time;
import std::time::clock;

fn void handle_event(enet::Host* host, int kind, enet::Event* event, Clock now)
{
	Player* player = &g_players[event.slot];
	switch (kind)
	{
		case enet::CONNECT:
			if (event.data == shared::PROTOCOL_VERSION)
			{
				join_player(event.slot, now);
				return;
			}
		case enet::RECEIVE:
			if (player.box.id && now >= player.joined_at && event.channel == shared::INPUT_CHANNEL &&
				player.commands.receive(event.bytes[:event.data], now + time::ms(mem::@atomic_load(g_processing_delay_ms)))) return;
		case enet::DISCONNECT:
			*player = {};
			return;
		default:
			return;
	}
	host.drop(event.slot);
	*player = {};
}

fn void publish(enet::Host* host, WorldState state, Clock now)
{
	char[shared::MAX_SNAPSHOT] bytes;
	foreach (slot, &player : g_players)
	{
		if (!player.box.id || now < player.joined_at) continue;
		state.self_id = player.box.id;
		int size = shared::encode_snapshot(&state, player.commands.applied, bytes[..]);
		if (!host.send((int)slot, shared::SNAPSHOT_CHANNEL, bytes[:size], false))
		{
			host.drop((int)slot);
			*player = {};
		}
	}
	host.flush();
}

fn int serve(void* argument)
{
	enet::Host* host = (enet::Host*)argument;
	Clock next = clock::now();
	long tick = 0;
	while (mem::@atomic_load(g_accepting))
	{
		enet::Event event;
		int kind = host.poll(&event, 2);
		if (kind < 0)
		{
			io::eprintn("ENet service failed.");
			return 1;
		}
		if (kind > 0) handle_event(host, kind, &event, clock::now());
		Clock now = clock::now();
		// Bound catch-up after suspension. Never advance movement from a packet callback.
		if (now - next > 4 * shared::TICK) next = now;
		while (now >= next)
		{
			WorldState state = advance_world(next);
			state.tick = ++tick;
			if (tick % shared::SNAPSHOT_TICKS == 0) publish(host, state, next);
			next = next + shared::TICK;
		}
	}
	return 0;
}
