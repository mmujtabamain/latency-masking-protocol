module server;

import gpui;
import shared;
import enet;
import std::core::mem;
import std::io;
import std::math;
import std::thread;
import std::time::clock;
bool g_headless;
bool g_accepting = true;
String g_bind    = shared::DEFAULT_HOST;
int g_port       = shared::DEFAULT_PORT;
shared::WindowGeometry g_window;
const int VIEW_WIDTH = 1180;
const int VIEW_HEIGHT = 780;
int g_processing_delay_ms;
Trace g_trace;
DelayField g_processing_delay = { .draft[0] = '0', .length = 1 };
fn void usage()
{
	io::printfn("Usage: server [--headless] [--bind <address>] [--port <port>] [--window <x> <y> <width> <height>]");
	io::printfn("              [--processing-delay <ms>] [--trace <file>]");
	io::printfn("              [--spatial] [--impair server[:<port>][@<start ms>]=<delay ms>[/<jitter ms>[/<loss %%>]]]...");
}

fn bool parse_args(String[] args)
{
	for (int i = 1; i < (int)args.len; i++)
	{
		String arg = args[i];
		if (arg == "--window")
		{
			if (!shared::parse_window_geometry(args, i, &g_window))
			{
				io::eprintn("Invalid --window; expected --window <x> <y> <width> <height>.");
				return false;
			}
			i += 4;
			continue;
		}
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
			case "--processing-delay":
				if (i + 1 >= (int)args.len) return false;
				int delay = args[++i].to_int() ?? -1;
				if (delay < 0 || delay > shared::MAX_DELAY_MS) return false;
				g_processing_delay_ms = delay;
			case "--trace":
				if (i + 1 >= (int)args.len || !g_trace.start(args[++i], "server")) return false;
			case "--spatial":
				g_spatial = true;
			case "--impair":
				if (i + 1 >= (int)args.len || !g_impair.add(args[++i])) return false;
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

fn int run_gui()
{
	return gpui::run(
		{
			.title = "LMP Server",
			.width = g_window.set ? g_window.width : (float)VIEW_WIDTH,
			.height = g_window.set ? g_window.height : (float)VIEW_HEIGHT,
			.render = &render,
			.has_position = g_window.set,
			.left = g_window.left,
			.top = g_window.top,
		}
	);
}

fn int main(String[] args)
{
	if (!parse_args(args))
	{
		usage();
		return 0;
	}

	if (enet::enet_initialize() != 0) return 1;
	defer enet::enet_deinitialize();
	enet::Host host;
	if (!host.open(g_bind, g_port, shared::MAX_CLIENTS, shared::CHANNELS, true, shared::PROTOCOL_VERSION))
	{
		io::eprintfn("Could not bind UDP %s:%d.", g_bind, g_port);
		return 1;
	}
	defer host.close();
	// Session and grant IDs are scoped to this server run.
	if (!start_protocol((ulong)clock::now() ^ (ulong)g_port << 40))
	{
		io::eprintn("Could not register the LMP streams.");
		return 1;
	}
	defer stop_protocol();
	io::eprintfn("ENet listening on %s:%d", g_bind, g_port);
	defer g_trace.stop();
	if (g_headless)
	{
		return serve(&host);
	}

	g_map_mutex.init()!!;
	Thread network;
	if (catch err = network.create(&serve, &host)) return 1;
	defer
	{
		mem::@atomic_store(g_accepting, false);
		(void)network.join();
	}
	return run_gui();
}
