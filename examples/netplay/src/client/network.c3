module client;

import enet;
import game;
import lmp;
import gpui;
import shared;
import std::core::mem;
import std::io;
import std::thread;
import std::time;
import std::time::clock;

Thread g_network;
bool g_network_running;

// LMP is on by default (adaptive direct routes); --no-lmp or --mode server turns it off.
Mode g_mode = Mode.ADAPTIVE;
bool g_spatial;   // --spatial: the server assigns interest cells; skip the global subscription
RemoteView g_remote;
Position[shared::MAX_CLIENTS] g_display;
UpdatePath[shared::MAX_CLIENTS] g_paths;   // where each remote player's motion comes from now
game::SessionStats g_stats;

fn void on_protocol_event(void* context, lmp::Event* e)
{
	Session* session = (Session*)context;
	if (e.stream == shared::MOVEMENT_STREAM && e.type == EventType.PREVIEW)
	{
		g_remote.on_preview(session.core, e.id.session, shared::now_us());
	}
}

// The network thread owns both ENet hosts and the protocol core. It publishes the world, the
// display positions of remote players and the diagnostics under the state mutex.
fn int network_thread(void* argument)
{
	WorkerArg* arg = (WorkerArg*)argument;
	uint attempt = arg.attempt;
	mem::free(arg);
	Session* session = mem::new(Session);
	defer mem::free(session);
	lmp::Config config = lmp::default_config();
	config.expiry_initial = 4 * lmp::SEC + 500 * lmp::MS;
	if (!session.open((String)g_connect_host[:g_connect_host_length], g_connect_port, g_mode, config,
		{ .context = session, .on_event = &on_protocol_event }, 0, g_spatial, g_mode == Mode.SERVER))
	{
		set_error("Could not connect to the server.", attempt);
		return 0;
	}
	defer session.close();
	Clock next = {};
	long next_frame;
	int last_send = -1;
	int last_receive = -1;
	while (attempt_is_current(attempt))
	{
		int send = mem::@atomic_load(g_sending_delay_ms);
		int receive = mem::@atomic_load(g_receiving_delay_ms);
		if (send != last_send || receive != last_receive)
		{
			uint tx = (uint)send * 1000;
			uint rx = (uint)receive * 1000;
			if (!session.upstream.impair(0, tx, 0, 0) || !session.upstream.receive_delay(rx) ||
				(session.peers.is_open() && (!session.peers.impair(0, tx, 0, 0) || !session.peers.receive_delay(rx))))
			{
				set_error("Could not configure network delays.", attempt);
				return 1;
			}
			last_send = send;
			last_receive = receive;
		}
		PollResult result = session.poll(1);
		if (result == PollResult.FAILED) break;
		if (result == PollResult.SNAPSHOT)
		{
			if (!set_world(&session.world, attempt, session)) return 0;
			if (!next)
			{
				io::eprintfn("Joined ENet world as player %d (%s mode)", session.world.self_id, g_mode.name());
				next = clock::now();
			}
		}
		if (!session.id) continue;
		Clock now = clock::now();
		MoveInput[shared::INPUT_HISTORY] inputs;
		MoveInput[shared::INPUT_HISTORY] recent;
		long newest;
		long recent_newest;
		int recent_count;
		g_state_mutex.lock()!!;
		bool sampled = now >= next;
		if (now - next > 4 * shared::TICK) next = now;
		while (now >= next)
		{
			// Held keys always steer; otherwise Random motion walks the player around.
			MoveInput input = input_direction(g_held);
			if (g_random_motion && !input.dx && !input.dy) input = g_wander.wander(g_wander_tick++, g_prediction.position);
			if (!g_prediction.push(input, next))
			{
				g_state_mutex.unlock();
				set_error("Input history exhausted. Reconnect to synchronize.", attempt);
				return 1;
			}
			next = next + shared::TICK;
		}
		int count = g_prediction.batch(session.sent, now, inputs[..], &newest);
		if (sampled && g_mode.peers()) recent_count = g_prediction.recent(recent[..], &recent_newest);
		long at = shared::now_us();
		bool frame = at >= next_frame;
		if (frame)
		{
			next_frame = at + 4_000;
			WorldState* world = &g_client.world;
			for (int i = 0; i < world.count; i++)
			{
				g_display[i] = g_remote.display(&world.boxes[i], &g_remote_motion, session.movement(), now, at);
				g_paths[i] = g_remote.path(session.core, world.boxes[i].id, at, g_mode);
			}
			g_stats = game::stats(session, &g_remote);
		}
		g_state_mutex.unlock();
		if (sampled || frame) (void)gpui::notify();
		if (count && !session.send_inputs(newest, inputs[:count])) break;
		if (recent_count) (void)session.preview_inputs(recent_newest, recent[:recent_count]);
	}
	set_error(session.id ? "Connection to the server was lost." : "Could not join the server.", attempt);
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
