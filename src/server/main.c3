module server;

import gpui;
import shared;
import shared::http;
import std::core::dstring;
import std::core::mem;
import std::io;
import std::math;
import std::net;
import std::net::tcp;
import std::thread;
import std::time;
import std::time::clock;

bool g_headless;
bool g_accepting = true;
String g_bind    = shared::DEFAULT_HOST;
int g_port       = shared::DEFAULT_PORT;
tcp::TcpServerSocket g_listener;

const int VIEW_WIDTH = 720;
const int VIEW_HEIGHT = 730;
const int CONTROLS_HEIGHT = 112;
const NanoDuration MAP_INTERPOLATION = (NanoDuration)(100 * 1_000_000);

int g_processing_delay_ms;
DelayField g_processing_delay = { .draft[0] = '0', .length = 1 };
WorldMotion g_map_motion;
Clock g_map_active_until;
bool g_show_server_positions;

struct ConnectionArg
{
	tcp::TcpSocket socket;
}

struct WorldFeed
{
	WorldState previous;
	Clock checkpoint;
}

fn void usage()
{
	io::printfn("Usage: server [--headless] [--bind <address>] [--port <port>]");
}

fn bool parse_args(String[] args)
{
	for (int i = 1; i < (int)args.len; i++)
	{
		String arg = args[i];
		switch (arg)
		{
			case "--headless":
				g_headless = true;
			case "--bind":
				if (i + 1 >= (int)args.len) return false;
				g_bind = args[++i];
			case "--port":
				if (i + 1 >= (int)args.len) return false;
				g_port = args[++i].to_int() ?? 0;
				if (g_port <= 0 || g_port > 65535) return false;
			case "--help":
			case "-h":
				return false;
			default:
				io::eprintfn("Unknown argument: %s", arg);
				return false;
		}
	}
	return true;
}

fn void handle_world_request(tcp::TcpSocket* socket, http::Request* request, WorldFeed* feed)
{
	int delay = mem::@atomic_load(g_processing_delay_ms);
	if (delay > 0) (void)thread::sleep_ms(delay);

	WorldState state;
	DString snapshot = { };
	int status = 200;
	String body;
	if (request.path == "/join")
	{
		if (world_join(&state) == 0)
		{
			status = 503;
			body = "server full\n";
		}
	}
	else
	{
		int id;
		MoveInput[shared::MAX_INPUT_BATCH] inputs;
		int count = shared::wire_decode_input(request.body, &id, inputs[..]);
		if (count == 0)
		{
			status = 400;
			body = "bad input\n";
		}
		else if (!world_input(id, inputs[:count], &state))
		{
			status = 404;
			body = "unknown client\n";
		}
	}
	if (status == 200)
	{
		if (request.path == "/join") *feed = { state, clock::now() };
		shared::wire_encode_state(&state, &snapshot);
		body = snapshot.str_view();
		if (!g_headless) (void)gpui::notify();
	}
	(void)http::respond(socket, status, body);
}

fn void handle_motion(tcp::TcpSocket* socket, String body, WorldFeed* feed)
{
	int id;
	MoveInput[shared::MAX_INPUT_BATCH] deltas;
	int count = shared::wire_decode_motion(body, &id, deltas[..]);
	if (count < 0)
	{
		(void)http::respond(socket, 400, "bad movement\n");
		return;
	}
	WorldState state;
	long applied;
	int delay = mem::@atomic_load(g_processing_delay_ms);
	int status = world_motion(id, deltas[:count], delay, &state, &applied);
	if (status != 200)
	{
		(void)http::respond(socket, status, status == 404 ? "unknown client\n" : "movement queue full\n");
		return;
	}

	Clock now = clock::now();
	bool checkpoint = feed.previous.self_id != id || now >= feed.checkpoint + time::ms(shared::CHECKPOINT_MS);
	DString response = {};
	shared::wire_encode_update(&state, &feed.previous, applied, checkpoint, &response);
	feed.previous = state;
	if (checkpoint) feed.checkpoint = now;
	(void)http::respond(socket, 200, response.str_view());
	if (!g_headless) (void)gpui::notify();
}

fn void handle_request(tcp::TcpSocket* socket, http::Request* request, WorldFeed* feed)
{
	if (request.method == "POST" && request.path == "/motion")
	{
		handle_motion(socket, request.body, feed);
		return;
	}
	if (request.method == "POST" && (request.path == "/join" || request.path == "/input"))
	{
		handle_world_request(socket, request, feed);
		return;
	}
	if (request.method == "POST" && request.path == "/leave")
	{
		int id = request.body.trim().to_int() ?? 0;
		if (id > 0) world_leave(id);
		(void)http::respond(socket, 200, "ok\n");
	}
	else if (request.method == "GET" && request.path == "/state")
	{
		WorldState state;
		DString body = { };
		world_snapshot(&state);
		shared::wire_encode_state(&state, &body);
		(void)http::respond(socket, 200, body.str_view());
	}
	else if (request.method == "GET" && request.path == "/health")
	{
		(void)http::respond(socket, 200, "ok\n");
	}
	else
	{
		(void)http::respond(socket, 404, "not found\n");
	}

	if (!g_headless) (void)gpui::notify();
}

fn int connection_thread(void* argument)
{
	@pool_init(mem, 1 << 16)
	{
		ConnectionArg* arg    = (ConnectionArg*)argument;
		tcp::TcpSocket socket = arg.socket;
		mem::free(arg);

		char[http::MAX_HEADER * 2] buffer;
		WorldFeed feed = {};
		while (true)
		{
			http::Request request;
			if (!http::read_request(&socket, buffer[..], &request)) break;
			@pool()
			{
				handle_request(&socket, &request, &feed);
			};
		}
		(void)socket.close();
	};
	return 0;
}

fn int tick_thread(void* argument)
{
	Clock last_frame = clock::now();
	Clock next_idle_refresh = last_frame + time::sec(1);
	while (mem::@atomic_load(g_accepting))
	{
		(void)thread::sleep_ms(16);
		Clock now = clock::now();
		if (last_frame < mem::@atomic_load(g_map_active_until) || now >= next_idle_refresh)
		{
			(void)gpui::notify();
			next_idle_refresh = now + time::sec(1);
		}
		last_frame = now;
	}
	return 0;
}

fn int accept_loop(void* argument)
{
	while (mem::@atomic_load(g_accepting))
	{
		tcp::TcpSocket? accepted = tcp::accept(&g_listener);
		if (catch err = accepted)
		{
			io::eprintfn("accept failed (%d)", (int)(iptr)err);
			(void)thread::sleep_ms(100);
			continue;
		}

		ConnectionArg* arg = (ConnectionArg*)mem::malloc(ConnectionArg::size);
		arg.socket = accepted;
		Thread worker;
		if (catch err = worker.create(&connection_thread, arg))
		{
			io::eprintfn("could not start connection thread (%d)", (int)(iptr)err);
			(void)accepted.close();
			mem::free(arg);
			continue;
		}
		(void)worker.detach();
	}
	return 0;
}

fn void processing_delay_changed(String value)
{
	g_processing_delay.edit(value);
}

fn void apply_processing_delay()
{
	int delay = g_processing_delay.milliseconds();
	g_processing_delay.invalid = delay < 0;
	if (!g_processing_delay.invalid) mem::@atomic_store(g_processing_delay_ms, delay);
	(void)gpui::notify();
}

fn void submit_processing_delay(String value)
{
	processing_delay_changed(value);
	apply_processing_delay();
}

fn void toggle_server_positions()
{
	g_show_server_positions = !g_show_server_positions;
	(void)gpui::notify();
}

fn gpui::Element render_controls(int player_count)
{
	int applied = mem::@atomic_load(g_processing_delay_ms);
	gpui::Element status = g_processing_delay.invalid
		? gpui::textf("Enter a whole number from 0 to %d ms.", shared::MAX_DELAY_MS).text_color(0xFCA5A5FF)
		: gpui::textf("Active delay %d ms", applied).text_color(0xA1A1AAFF);
	return gpui::div().width_full().height(CONTROLS_HEIGHT).flex_none().flex().flex_col().gap(8)
		.padding_x(16).padding_y(10).bg(0x18181BFF)
		.child(gpui::textf("Server %s:%d  ·  %d connected", g_bind, g_port, player_count)
			.text_size(14).text_color(0xF4F4F5FF))
		.child(gpui::div().flex().items_center().gap(10)
			.child(gpui::text("Processing delay (ms)").text_size(13).text_color(0xD4D4D8FF))
			.child(gpui::input("processing-delay").width(80).value(g_processing_delay.value())
				.on_change(&processing_delay_changed).on_submit(&submit_processing_delay))
			.child(gpui::button("Apply").flex_none().padding_x(14).height(32).rounded(6)
				.bg(0xE4E4E7FF).text_color(0x18181BFF).on_click(&apply_processing_delay)))
		.child(gpui::div().flex().items_center().justify_between().gap(12)
			.child(status.text_size(12))
			.child(gpui::checkbox("Show server positions", g_show_server_positions)
				.text_size(12).text_color(0xD4D4D8FF).on_click(&toggle_server_positions)));
}

fn gpui::Element render()
{
	WorldState state;
	world_snapshot(&state);
	Clock now = clock::now();
	g_map_motion.update(&state, now, MAP_INTERPOLATION);
	mem::@atomic_store(g_map_active_until, g_map_motion.active_until);
	float width = VIEW_WIDTH;
	float height = VIEW_HEIGHT;
	gpui::viewport_size(&width, &height);
	float size = math::max(0.0f, math::min(width, height - CONTROLS_HEIGHT) - 24);
	float scale = size / shared::WORLD_WIDTH;
	gpui::Element map = gpui::div().relative().size(size, size).flex_none().overflow_hidden();
	if (size > 0)
	{
		map = map.child(shared::grid(size, size, 0, 0, shared::GRID_STEP * scale));
		if (g_show_server_positions)
		{
			foreach (&box : state.boxes[:state.count])
			{
				map = map.child(shared::player_ghost(box.color, box.x * scale, box.y * scale, shared::BOX_SIZE * scale));
			}
		}
		for (int i = 0; i < state.count; i++)
		{
			Position position = g_map_motion.boxes[i].position_at(now);
			map = map.child(shared::player_square(&state.boxes[i], position.x * scale, position.y * scale,
				shared::BOX_SIZE * scale, false));
		}
	}
	return gpui::div().size_full().flex().flex_col().overflow_hidden().bg(0x0B0B0DFF)
		.child(render_controls(state.count))
		.child(gpui::div().width_full().flex_1().center().child(map));
}

fn int run_gui()
{
	return gpui::run(
		{
			.title = "LMP Server",
			.width = VIEW_WIDTH,
			.height = VIEW_HEIGHT,
			.render = &render,
		}
	);
}

fn void main(String[] args)
{
	if (!parse_args(args))
	{
		usage();
		return;
	}

	world_init();

	tcp::TcpServerSocket? listener = tcp::listen(g_bind, g_port, 128, net::SocketOption.REUSEADDR);
	if (catch err = listener)
	{
		io::eprintfn("Could not listen on %s:%d (%d).", g_bind, g_port, (int)(iptr)err);
		return;
	}
	g_listener = listener;

	io::printfn("Listening on http://%s:%d (%s)", g_bind, g_port, g_headless ? "headless" : "gui");

	Thread acceptor;
	if (catch err = acceptor.create(&accept_loop, null))
	{
		io::eprintfn("Could not start listener thread (%d).", (int)(iptr)err);
		return;
	}
	(void)acceptor.detach();

	if (g_headless)
	{
		while (true) (void)thread::sleep_ms(1000);
	}

	Thread ticker;
	if (catch err = ticker.create(&tick_thread, null))
	{
		io::eprintfn("Could not start the repaint thread (%d).", (int)(iptr)err);
		return;
	}
	(void)run_gui();
	mem::@atomic_store(g_accepting, false);
	(void)ticker.join();
}
