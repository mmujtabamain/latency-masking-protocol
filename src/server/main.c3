module server;

import gpui;
import shared;
import shared::http;
import std::core::dstring;
import std::core::mem;
import std::io;
import std::net;
import std::net::tcp;
import std::thread;

bool g_headless;
bool g_accepting = true;
String g_bind    = shared::DEFAULT_HOST;
int g_port       = shared::DEFAULT_PORT;
tcp::TcpServerSocket g_listener;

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

	gpui::Element[shared::MAX_CLIENTS + 1] children;
	int count = 0;

	children[count++] = gpui::textf("Server  %s:%d  ·  %d client(s)", g_bind, g_port, state.count).absolute().left(16)
		.top(12)
		.text_size(14)
		.text_color(0xA1A1AAFF);

	for (int i = 0; i < state.count; i++)
	{
		BoxState* box = &state.boxes[i];
		float left    = (float)(box.x - shared::BOX_SIZE / 2);
		float top     = (float)(box.y - shared::BOX_SIZE / 2);
		children[count++] = gpui::div().absolute().left(left).top(top).size(shared::BOX_SIZE, shared::BOX_SIZE)
			.rounded(9)
			.bg(box.color)
			.flex()
			.items_center()
			.justify_center()
			.child(gpui::textf("%d", box.id).text_size(13).text_color(0xFFFFFFFF));
	}

	return gpui::div().size_full().bg(0x0B0B0FFF).children(children[:count]);
}

fn int run_gui()
{
	return gpui::run(
		{
			.title = "LMP Server",
			.width = shared::WORLD_WIDTH,
			.height = shared::WORLD_HEIGHT + 40,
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
