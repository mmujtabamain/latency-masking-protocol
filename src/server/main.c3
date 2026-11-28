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
const int HEADER_HEIGHT = 42;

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

fn void handle_request(tcp::TcpSocket* socket, http::Request* request)
{
	WorldState state;
	DString body = { };

	if (request.method == "POST" && request.path == "/join")
	{
		int id = world_join(&state);
		if (id == 0)
		{
			(void)http::respond(socket, 503, "server full\n");
			return;
		}
		shared::wire_encode_state(&state, &body);
		(void)http::respond(socket, 200, body.str_view());
	}
	else if (request.method == "POST" && request.path == "/input")
	{
		int id;
		int dx;
		int dy;
		if (!shared::wire_decode_input(request.body, &id, &dx, &dy))
		{
			(void)http::respond(socket, 400, "bad input\n");
			return;
		}
		if (!world_input(id, dx, dy, &state))
		{
			(void)http::respond(socket, 404, "unknown client\n");
			return;
		}
		shared::wire_encode_state(&state, &body);
		(void)http::respond(socket, 200, body.str_view());
	}
	else if (request.method == "POST" && request.path == "/leave")
	{
		int id = request.body.trim().to_int() ?? 0;
		if (id > 0) world_leave(id);
		(void)http::respond(socket, 200, "ok\n");
	}
	else if (request.method == "GET" && request.path == "/state")
	{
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
			handle_request(&socket, &request);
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

fn gpui::Element render()
{
	WorldState state;
	world_snapshot(&state);
	float width = VIEW_WIDTH;
	float height = VIEW_HEIGHT;
	gpui::viewport_size(&width, &height);
	float size = math::max(0.0f, math::min(width, height - HEADER_HEIGHT) - 24);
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
		.child(gpui::div().height(HEADER_HEIGHT).flex_none().flex().items_center().padding_x(16).bg(0x18181BFF)
			.child(gpui::textf("Server %s:%d  ·  %d connected", g_bind, g_port, state.count)
				.text_size(14).text_color(0xF4F4F5FF)))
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
