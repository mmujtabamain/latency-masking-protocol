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

bool g_headless;
bool g_accepting = true;
String g_bind    = shared::DEFAULT_HOST;
int g_port       = shared::DEFAULT_PORT;
tcp::TcpServerSocket g_listener;

const int VIEW_WIDTH = 720;
const int VIEW_HEIGHT = 730;
const int CONTROLS_HEIGHT = 132;
// Both directions together must fit inside the connection and player timeouts.
const int MAX_DELAY_MS = 2000;

struct DelaySettings
{
	int to_server_ms;
	int to_client_ms;
}

struct DelayField
{
	char[16] value;
	int length;
}

Mutex g_delay_mutex;
DelaySettings g_delays;
DelayField g_to_server = { .value[0] = '0', .length = 1 };
DelayField g_to_client = { .value[0] = '0', .length = 1 };
bool g_invalid_delays;

struct ConnectionArg
{
	tcp::TcpSocket socket;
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

fn DelaySettings delay_settings()
{
	g_delay_mutex.lock()!!;
	defer g_delay_mutex.unlock();
	return g_delays;
}

fn void handle_world_request(tcp::TcpSocket* socket, http::Request* request)
{
	DelaySettings delays = delay_settings();
	if (delays.to_server_ms > 0) (void)thread::sleep_ms(delays.to_server_ms);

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
		int dx;
		int dy;
		if (!shared::wire_decode_input(request.body, &id, &dx, &dy))
		{
			status = 400;
			body = "bad input\n";
		}
		else if (!world_input(id, dx, dy, &state))
		{
			status = 404;
			body = "unknown client\n";
		}
	}
	if (status == 200)
	{
		shared::wire_encode_state(&state, &snapshot);
		body = snapshot.str_view();
		if (!g_headless) (void)gpui::notify();
	}
	if (delays.to_client_ms > 0) (void)thread::sleep_ms(delays.to_client_ms);
	(void)http::respond(socket, status, body);
}

fn void handle_request(tcp::TcpSocket* socket, http::Request* request)
{
	if (request.method == "POST" && (request.path == "/join" || request.path == "/input"))
	{
		handle_world_request(socket, request);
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
		while (true)
		{
			http::Request request;
			if (!http::read_request(&socket, buffer[..], &request)) break;
			@pool()
			{
				handle_request(&socket, &request);
			};
		}
		(void)socket.close();
	};
	return 0;
}

fn int tick_thread(void* argument)
{
	while (g_accepting)
	{
		(void)thread::sleep_ms(1000);
		if (!g_headless) (void)gpui::notify();
	}
	return 0;
}

fn int accept_loop(void* argument)
{
	while (g_accepting)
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

fn void update_delay_field(DelayField* field, String value)
{
	field.length = 0;
	if (value.len > field.value.len) return;
	field.length = (int)value.len;
	if (field.length > 0) mem::copy(&field.value, value.ptr, field.length);
}

fn void to_server_changed(String value)
{
	update_delay_field(&g_to_server, value);
}

fn void to_client_changed(String value)
{
	update_delay_field(&g_to_client, value);
}

fn int parse_delay_ms(DelayField* field)
{
	String value = ((String)field.value[:field.length]).trim();
	for (sz i = 0; i < value.len; i++)
	{
		if (value[i] < '0' || value[i] > '9') return -1;
	}
	int delay = value.to_int() ?? -1;
	return delay <= MAX_DELAY_MS ? delay : -1;
}

fn void apply_delays()
{
	int to_server = parse_delay_ms(&g_to_server);
	int to_client = parse_delay_ms(&g_to_client);
	g_invalid_delays = to_server < 0 || to_client < 0;
	if (!g_invalid_delays)
	{
		g_delay_mutex.lock()!!;
		g_delays = { to_server, to_client };
		g_delay_mutex.unlock();
	}
	(void)gpui::notify();
}

fn void submit_delays(String value)
{
	apply_delays();
}

fn gpui::Element render_controls(int player_count)
{
	DelaySettings delays = delay_settings();
	gpui::Element status = g_invalid_delays
		? gpui::textf("Enter a whole number from 0 to %d ms in each field.", MAX_DELAY_MS).text_color(0xFCA5A5FF)
		: gpui::textf("Applied delays  ·  To server %d ms  ·  To client %d ms", delays.to_server_ms, delays.to_client_ms)
			.text_color(0xA1A1AAFF);
	return gpui::div().width_full().height(CONTROLS_HEIGHT).flex_none().flex().flex_col().gap(8)
		.padding_x(16).padding_y(10).bg(0x18181BFF)
		.child(gpui::textf("Server %s:%d  ·  %d connected", g_bind, g_port, player_count)
			.text_size(14).text_color(0xF4F4F5FF))
		.child(gpui::div().flex().items_end().gap(10)
			.child(gpui::div().flex_1().flex().flex_col().gap(4)
				.child(gpui::text("Client → server (ms)").text_size(12).text_color(0xD4D4D8FF))
				.child(gpui::input("to-server-delay").value((String)g_to_server.value[:g_to_server.length])
					.on_change(&to_server_changed).on_submit(&submit_delays)))
			.child(gpui::div().flex_1().flex().flex_col().gap(4)
				.child(gpui::text("Server → client (ms)").text_size(12).text_color(0xD4D4D8FF))
				.child(gpui::input("to-client-delay").value((String)g_to_client.value[:g_to_client.length])
					.on_change(&to_client_changed).on_submit(&submit_delays)))
			.child(gpui::button("Apply delays").flex_none().padding_x(14).height(34).rounded(6)
				.bg(0xE4E4E7FF).text_color(0x18181BFF).on_click(&apply_delays)))
		.child(status.text_size(12));
}

fn gpui::Element render()
{
	WorldState state;
	world_snapshot(&state);
	float width = VIEW_WIDTH;
	float height = VIEW_HEIGHT;
	gpui::viewport_size(&width, &height);
	float size = math::max(0.0f, math::min(width, height - CONTROLS_HEIGHT) - 24);
	float scale = size / shared::WORLD_WIDTH;
	gpui::Element map = gpui::div().relative().size(size, size).flex_none().overflow_hidden();
	if (size > 0)
	{
		map = map.child(shared::grid(size, size, 0, 0, shared::GRID_STEP * scale));
		foreach (&box : state.boxes[:state.count])
		{
			map = map.child(shared::player_square(box, box.x * scale, box.y * scale, shared::BOX_SIZE * scale, false));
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
	g_delay_mutex.init()!!;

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

	Thread ticker;
	if (catch err = ticker.create(&tick_thread, null))
	{
		io::eprintfn("Could not start the repaint thread (%d).", (int)(iptr)err);
		return;
	}
	(void)ticker.detach();

	if (g_headless)
	{
		while (true) (void)thread::sleep_ms(1000);
	}

	(void)run_gui();
	g_accepting = false;
}
