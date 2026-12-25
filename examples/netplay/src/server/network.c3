module server;

import enet;
import gpui;
import lmp;
import lmp_full;
import netview;
import shared;
import std::core::mem;
import std::io;
import std::time;
import std::time::clock;

lmp::ServerCore* g_core;
lmp_full::ServerDiscovery g_server_full;
bool g_relay_enabled = true;
long g_last_timing;
long g_last_service;

fn bool start_protocol(ulong run)
{
	g_core = mem::new(lmp::ServerCore);
	g_core.init(lmp::default_config(), run, {});
	g_server_full.init(g_core);
	ulong[1 + shared::CELLS] movement_groups;
	movement_groups[0] = shared::GLOBAL_GROUP;
	for (int i = 0; i < shared::CELLS; i++) movement_groups[i + 1] = shared::CELL_GROUP_BASE + (ulong)i;
	// One movement element per input sequence: a single direction code.
	return g_core.register_stream(shared::MOVEMENT_STREAM, movement_groups[..], shared::INPUT_HISTORY, 1);
}

fn void stop_protocol()
{
	if (!g_core) return;
	g_core.free();
	mem::free(g_core);
	g_core = null;
	g_server_full = {};
}

shared::Impairments g_impair;
bool g_spatial;

// The server window's view of the overlay. The ENet thread captures into g_net_live and
// publishes a copy under g_map_mutex; the GUI copies g_net out (window.c3).
netview::Snapshot g_net_live;
netview::Snapshot g_net;
long g_last_capture;
long g_input_batches;           // movement input batches received (window counter)
ulong[shared::MAX_CLIENTS] g_reported_coverage; // last sequence sent to the core as coverage per ENet slot
const long CAPTURE_INTERVAL = 100 * lmp::MS;
bool g_clear_feed;              // GUI request, handled on the ENet thread

// Live server-leg impairment from the window: delay (ms) and loss (percent) on every datagram the
// server sends. g_live_impair_version changes on every edit so the ENet thread applies it once.
int g_live_delay_ms;
int g_live_loss_percent;
int g_live_impair_version;
int g_live_impair_applied;

fn void capture_network(enet::Host* host, long now)
{
	netview::Seed[shared::MAX_CLIENTS] seeds;
	int count;
	foreach (conn, &player : g_players)
	{
		if (!player.box.id) continue;
		seeds[count++] = { .conn = (int)conn, .player = player.box.id, .x = player.box.x, .y = player.box.y,
			.cell = g_spatial && player.interests ? player.cell : shared::cell_of(player.box.x, player.box.y),
			.color = player.box.color };
	}
	if (mem::@atomic_load(g_clear_feed))
	{
		mem::@atomic_store(g_clear_feed, false);
		g_net_live.clear_feed();
	}
	g_net_live.capture(g_core, seeds[:count], now, g_input_batches);
	g_map_mutex.lock()!!;
	g_net = g_net_live;
	g_map_mutex.unlock();
	(void)gpui::notify();
}

fn void apply_live_impairment(enet::Host* host)
{
	int version = mem::@atomic_load(g_live_impair_version);
	if (version == g_live_impair_applied) return;
	g_live_impair_applied = version;
	int delay = mem::@atomic_load(g_live_delay_ms);
	int loss = mem::@atomic_load(g_live_loss_percent);
	if (!host.impair(0, (uint)delay * 1000, 0, (uint)loss * 10_000))
	{
		io::eprintn("Could not apply the live server-leg impairment.");
		return;
	}
	g_trace.event(shared::now_us(), "impair", "\"host\":%d,\"port\":0,\"delay_us\":%d,\"jitter_us\":0,\"loss_ppm\":%d,\"live\":true",
		(int)shared::ImpairHost.SERVER, delay * 1000, loss * 10_000);
	io::eprintfn("Server-leg impairment set from the window: %d ms delay, %d%% loss.", delay, loss);
}
long g_cell_changes;

// Spatial interests: the server derives every right from the confirmed box center. A player
// publishes movement in its cell and subscribes to the 3x3 cells around it. A cell change moves
// the publication (grant transfer for recipients that stay relevant, revocation for the rest)
// and adjusts subscriptions; a client cannot widen its rights by reporting a position.
fn void update_spatial(long now)
{
	foreach (conn, &player : g_players)
	{
		if (!player.box.id || !player.session) continue;
		int slot = g_core.slot_of_conn((int)conn);
		if (slot < 0 || !g_core.sessions[slot].hello) continue;
		int cell = shared::cell_of(player.box.x, player.box.y);
		if (player.interests && cell == player.cell) continue;
		int[9] before;
		int before_count = player.interests ? shared::neighbourhood(player.cell, before[..]) : 0;
		int[9] after;
		int after_count = shared::neighbourhood(cell, after[..]);
		ulong from = player.interests ? shared::cell_group(player.cell) : 0;
		// Subscribe to new cells first so that recipients staying relevant keep their routes.
		for (int i = 0; i < after_count; i++)
		{
			bool had;
			for (int j = 0; j < before_count; j++) if (before[j] == after[i]) had = true;
			if (!had) g_core.subscribe(slot, shared::cell_group(after[i]), lmp::ROLE_SUBSCRIBE, now);
		}
		(void)g_core.move_publication(slot, shared::MOVEMENT_STREAM, from, shared::cell_group(cell), now);
		for (int j = 0; j < before_count; j++)
		{
			bool kept;
			for (int i = 0; i < after_count; i++) if (before[j] == after[i]) kept = true;
			if (!kept) g_core.unsubscribe(slot, shared::cell_group(before[j]), lmp::ROLE_SUBSCRIBE, now);
		}
		if (player.interests) g_cell_changes++;
		g_trace.event(now, "cell", "\"id\":%d,\"cell\":%d,\"from\":%d", player.box.id, cell, player.interests ? player.cell : -1);
		player.cell = cell;
		player.interests = true;
	}
}

fn void drop_player(enet::Host* host, int slot, long now)
{
	Player* player = &g_players[slot];
	if (player.box.id) g_trace.event(now, "leave", "\"id\":%d", player.box.id);
	g_core.on_disconnect(slot, now);
	g_reported_coverage[slot] = 0;
	*player = {};
}

fn void handle_event(enet::Host* host, int kind, enet::Event* event, Clock now)
{
	long now_us = shared::clock_us(now);
	Player* player = &g_players[event.slot];
	switch (kind)
	{
		case enet::CONNECT:
			if (event.data != shared::PROTOCOL_VERSION)
			{
				// Unsupported versions (and peer-link connect data) are refused cleanly.
				host.drop(event.slot);
				*player = {};
				return;
			}
			join_player(event.slot, now);
			g_reported_coverage[event.slot] = 0;
			uint ipv4;
			int port;
			(void)host.address(event.slot, &ipv4, &port);
			player.session = g_core.on_connect(event.slot, player.box.id, ipv4, (ushort)port);
			if (!player.session)
			{
				host.drop(event.slot);
				*player = {};
				return;
			}
		case enet::RECEIVE:
			if (!player.box.id) return;
			char[] bytes = event.bytes[:event.data];
			switch (event.channel)
			{
				case shared::INPUT_CHANNEL:
					if (now < player.joined_at ||
						!player.commands.receive(bytes, now + time::ms(mem::@atomic_load(g_processing_delay_ms))))
					{
						drop_player(host, event.slot, now_us);
						host.drop(event.slot);
						return;
					}
					g_input_batches++;
					if (mem::@atomic_load(g_relay_enabled)) relay_inputs(event.slot, bytes);
				case lmp::CHANNEL_CONTROL:
				case lmp::CHANNEL_EVENTS:
					// Plain clients never send HELLO. Announce a peer only once it opts in.
					int slot = g_core.slot_of_conn(event.slot);
					if (slot < 0) return;
					bool ready = g_core.sessions[slot].hello;
					g_core.on_receive(event.slot, event.channel, bytes, now_us);
					if (!ready && g_core.sessions[slot].hello) g_core.announce(slot, true);
				default:
					// Clients never send previews or snapshots upstream.
			}
		case enet::DISCONNECT:
			drop_player(host, event.slot, now_us);
		default:
			return;
	}
}

// Server-relayed preview mode: forward the direction codes as soon as the batch arrives, one
// element per sequence (newest header, count codes covering newest - count + 1 .. newest).
fn void relay_inputs(int slot, char[] bytes)
{
	MoveInput[shared::INPUT_HISTORY] inputs;
	long sequence;
	int count = shared::decode_inputs(bytes, inputs[..], &sequence);
	if (!count) return;
	int core_slot = g_core.slot_of_conn(slot);
	if (core_slot < 0) return;
	for (int i = 0; i < count; i++)
	{
		char[1] code = { (char)shared::direction_code(inputs[i]) };
		ulong element_sequence = (ulong)(sequence - count + 1 + i);
		(void)g_core.relay(core_slot, shared::MOVEMENT_STREAM, element_sequence, code[..]);
	}
}

fn void flush_protocol(enet::Host* host)
{
	while (lmp::Out* out = g_core.outbox.pop())
	{
		int slot = g_core.slot_of_conn(out.conn);
		if (slot < 0 || !g_core.sessions[slot].hello) continue;
		if (!host.deliver(out.conn, out.channel, out.bytes[:out.length], (int)lmp::channel_delivery(out.channel).ordinal))
		{
			io::eprintfn("lmp: could not queue %d bytes for slot %d", out.length, out.conn);
		}
	}
}

fn void publish(enet::Host* host, WorldState state, Clock now)
{
	char[shared::MAX_SNAPSHOT] bytes;
	foreach (slot, &player : g_players)
	{
		if (!player.box.id || now < player.joined_at) continue;
		state.self_id = player.box.id;
		int size = shared::encode_snapshot(&state, bytes[..]);
		if (!host.send((int)slot, shared::SNAPSHOT_CHANNEL, bytes[:size], false))
		{
			drop_player(host, (int)slot, shared::clock_us(now));
			host.drop((int)slot);
		}
	}
	host.flush();
}

fn int serve(void* argument)
{
	enet::Host* host = (enet::Host*)argument;
	Clock next = clock::now();
	long tick = 0;
	long started = shared::now_us();
	while (mem::@atomic_load(g_accepting))
	{
		g_impair.apply(shared::ImpairHost.SERVER, host, shared::now_us() - started, &g_trace);
		g_impair.report(shared::now_us(), &g_trace);
		if (!g_headless) apply_live_impairment(host);
		enet::Event event;
		int kind = host.poll(&event, 1);
		if (kind < 0)
		{
			io::eprintn("ENet service failed.");
			return 1;
		}
		if (kind > 0) handle_event(host, kind, &event, clock::now());
		Clock now = clock::now();
		long now_us = shared::clock_us(now);
		// Bound catch-up after suspension. Never advance movement from a packet callback.
		if (now - next > 4 * shared::TICK) next = now;
		while (now >= next)
		{
			WorldState state = advance_world(next);
			state.tick = ++tick;
			if (g_spatial) update_spatial(shared::clock_us(next));
			// The applied input sequence is the movement stream's coverage watermark; relaying it
			// lets subscribers drop covered previews and render from the authoritative snapshot.
			foreach (slot, &player : g_players)
			{
				if (!player.box.id || !player.session) continue;
				ulong coverage = (ulong)player.box.coverage;
				if (coverage <= g_reported_coverage[slot]) continue;
				int core_slot = g_core.slot_of_conn((int)slot);
				if (core_slot < 0 || !g_core.sessions[core_slot].hello) continue;
				lmp::Status status = g_core.coverage(core_slot, shared::MOVEMENT_STREAM, coverage);
				if (status == lmp::Status.OK || status == lmp::Status.INVALID) g_reported_coverage[slot] = coverage;
			}
			if (tick % shared::SNAPSHOT_TICKS == 0) publish(host, state, next);
			next = next + shared::TICK;
		}
		if (now_us - g_last_service >= 10 * lmp::MS)
		{
			g_last_service = now_us;
			g_core.service(now_us);
		}
		if (now_us - g_last_timing >= g_core.config.reevaluate_interval)
		{
			g_last_timing = now_us;
			long processing = (long)mem::@atomic_load(g_processing_delay_ms) * lmp::MS;
			g_core.processing_delay = processing;
			// Mean wait from receipt to simulation, plus half a snapshot interval, plus the delay.
			g_core.server_wait = processing + (long)g_consume_wait + (long)shared::TICK * shared::SNAPSHOT_TICKS / 2000;
			g_core.advertise_timing(shared::MOVEMENT_STREAM);
		}
		if (!g_headless && now_us - g_last_capture >= CAPTURE_INTERVAL)
		{
			g_last_capture = now_us;
			capture_network(host, now_us);
		}
		flush_protocol(host);
	}
	return 0;
}
