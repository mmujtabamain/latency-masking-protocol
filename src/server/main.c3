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
const int VIEW_WIDTH = 720;
const int VIEW_HEIGHT = 730;
const int CONTROLS_HEIGHT = 112;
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
				.bg(0xE4E4E7FF).text_color(0x18181BFF)
				.hover_bg(0xF4F4F5FF).active_bg(0xD4D4D8FF).on_click(&apply_processing_delay)))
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
			map = map.child(shared::player_square(box, box.x * scale, box.y * scale,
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
