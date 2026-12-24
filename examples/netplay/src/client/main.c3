module client;

import gpui;
import shared;
import netview;
import enet;
import game;
import std::core::mem;
import std::io;
import std::math;
import std::thread;
import std::time;
import std::time::clock;

enum UiState
{
	DISCONNECTED,
	CONNECTING,
	SWITCHING,  // Keep the previous world visible until the new session publishes a snapshot.
	CONNECTED,
	ERROR,
}

const uint HELD_UP    = 1;
const uint HELD_DOWN  = 2;
const uint HELD_LEFT  = 4;
const uint HELD_RIGHT = 8;

const int VIEW_WIDTH    = 900;
const int VIEW_HEIGHT   = 600;
const int MARKER_WIDTH  = 64;
const int MARKER_HEIGHT = 24;
const int CONTROL_BAR_INSET = 48;     // the bottom bar (Random motion, Debug)
const int CONTROL_PANEL_INSET = 276;  // with the debug panel open

struct MarkerPosition
{
	float x;
	float y;
}

struct ClientState
{
	UiState state;
	WorldState world;
	char[256] error;
	int error_length;
}

struct WorkerArg
{
	uint attempt;
}

Mutex g_state_mutex;
ClientState g_client;
Prediction g_prediction;
SnapshotHistory g_remote_motion;
uint g_attempt;
uint g_held;
bool g_stop;
bool g_focus_pending;
bool g_show_server_positions;
bool g_show_diagnostics;
bool g_show_paths = true;
Mode g_launch_mode = Mode.ADAPTIVE;
bool g_show_debug;              // the debug panel above the bottom bar is folded by default
bool g_random_motion;           // --random-motion or the Random motion button: the client moves itself
game::Script g_wander;
long g_wander_tick;
UiState g_last_ui_state;
int g_receiving_delay_ms;
DelayField g_receiving_delay = { .draft[0] = '0', .length = 1 };
int g_sending_delay_ms;
DelayField g_sending_delay = { .draft[0] = '0', .length = 1 };

char[128] g_host;
int g_host_length;
char[16] g_port;
int g_port_length;
char[128] g_connect_host;
int g_connect_host_length;
int g_connect_port;

fn void copy_buffer(char[] buffer, int* length, String value)
{
	int max = (int)buffer.len - 1;
	int len = (int)value.len;
	if (len > max) len = max;
	if (len > 0) mem::copy(buffer.ptr, value.ptr, len);
	*length = len;
}

fn bool key_matches(String key, String name)
{
	if (key.len != name.len) return false;
	for (sz i = 0; i < key.len; i++)
	{
		char a = key[i];
		char b = name[i];
		if (a >= 'A' && a <= 'Z') a = (char)(a + 32);
		if (b >= 'A' && b <= 'Z') b = (char)(b + 32);
		if (a != b) return false;
	}
	return true;
}

fn void set_error(String message, uint attempt)
{
	g_state_mutex.lock()!!;
	if (g_stop || g_attempt != attempt)
	{
		g_state_mutex.unlock();
		return;
	}
	g_client.state = UiState.ERROR;
	g_client.error_length = (int)message.len;
	if (g_client.error_length > 255) g_client.error_length = 255;
	if (g_client.error_length > 0) mem::copy(&g_client.error, message.ptr, g_client.error_length);
	g_state_mutex.unlock();
	(void)gpui::notify();
}

fn bool set_world(WorldState* world, uint attempt, Session* session)
{
	long acknowledged = session.applied;
	BoxState* self = game::local_box(world);
	if (!self) return false;

	g_state_mutex.lock()!!;
	if (g_stop || g_attempt != attempt)
	{
		g_state_mutex.unlock();
		return false;
	}
	if (g_client.state != UiState.CONNECTED)
	{
		g_prediction = {};
		g_remote_motion = {};
		g_remote = {};
		for (int i = 0; i < world.count; i++) g_display[i] = { world.boxes[i].x, world.boxes[i].y };
	}
	g_prediction.reconcile({ self.x, self.y }, acknowledged);
	g_remote_motion.record(world, clock::now());
	long now_us = shared::now_us();
	g_remote.on_snapshot(world, session.movement(), session.core, now_us);
	for (int i = 0; i < world.count; i++)
	{
		g_display[i] = g_remote.display(&world.boxes[i], &g_remote_motion, session.movement(), clock::now(), now_us);
		g_paths[i] = g_remote.path(session.core, world.boxes[i].id, now_us, g_mode);
	}
	g_client.world = *world;
	g_client.state = UiState.CONNECTED;
	g_state_mutex.unlock();
	return true;
}

fn bool attempt_is_current(uint attempt)
{
	g_state_mutex.lock()!!;
	bool current = !g_stop && g_attempt == attempt;
	g_state_mutex.unlock();
	return current;
}

fn void host_changed(String value)
{
	copy_buffer(g_host[..], &g_host_length, value);
}

fn void port_changed(String value)
{
	copy_buffer(g_port[..], &g_port_length, value);
}

fn void sending_delay_changed(String value)
{
	g_sending_delay.edit(value);
}

fn void receiving_delay_changed(String value)
{
	g_receiving_delay.edit(value);
}

fn bool store_delays()
{
	int send = g_sending_delay.milliseconds();
	int receive = g_receiving_delay.milliseconds();
	g_sending_delay.invalid = send < 0;
	g_receiving_delay.invalid = receive < 0;
	if (send < 0 || receive < 0) return false;
	mem::@atomic_store(g_sending_delay_ms, send);
	mem::@atomic_store(g_receiving_delay_ms, receive);
	return true;
}

fn void focus_world()
{
	(void)gpui::focus("world");
}

fn void apply_delays()
{
	if (store_delays() && g_last_ui_state == UiState.CONNECTED) focus_world();
	(void)gpui::notify();
}

fn void submit_sending_delay(String value)
{
	sending_delay_changed(value);
	apply_delays();
}

fn void submit_receiving_delay(String value)
{
	receiving_delay_changed(value);
	apply_delays();
}

fn void delay_focus_changed(bool focused)
{
	if (!focused) return;
	g_state_mutex.lock()!!;
	g_held = 0;
	g_state_mutex.unlock();
}

fn void connect_clicked()
{
	g_state_mutex.lock()!!;
	UiState state = g_client.state;
	g_state_mutex.unlock();
	if (state != UiState.DISCONNECTED && state != UiState.ERROR) return;
	if (!store_delays())
	{
		(void)gpui::notify();
		return;
	}

	copy_buffer(g_connect_host[..], &g_connect_host_length, (String)g_host[:g_host_length]);
	g_connect_port = ((String)g_port[:g_port_length]).to_int() ?? 0;
	if (g_connect_host_length == 0 || g_connect_port <= 0 || g_connect_port > 65535)
	{
		g_state_mutex.lock()!!;
		g_attempt++;
		uint attempt = g_attempt;
		g_state_mutex.unlock();
		set_error("Enter a valid host and port.", attempt);
		return;
	}

	start_connection();
}

fn void start_connection()
{
	g_state_mutex.lock()!!;
	g_attempt++;
	g_held = 0;
	uint attempt = g_attempt;
	g_client.state = g_client.state == UiState.CONNECTED ? UiState.SWITCHING : UiState.CONNECTING;
	g_client.error_length = 0;
	g_state_mutex.unlock();
	(void)gpui::notify();

	WorkerArg* arg = (WorkerArg*)mem::malloc(WorkerArg::size);
	arg.attempt = attempt;
	if (g_network_running) (void)g_network.join();
	g_network_running = false;
	if (catch err = g_network.create(&network_thread, arg))
	{
		mem::free(arg);
		set_error("Could not start the network thread.", attempt);
		return;
	}
	g_network_running = true;
}

fn void connect_submitted(String value)
{
	connect_clicked();
}

// Give arrows their own bits so releasing W cannot cancel a held up arrow.
fn uint movement_key(String key)
{
	if (key_matches(key, "w")) return HELD_UP;
	if (key_matches(key, "s")) return HELD_DOWN;
	if (key_matches(key, "a")) return HELD_LEFT;
	if (key_matches(key, "d")) return HELD_RIGHT;
	if (key_matches(key, "up")) return HELD_UP << 4;
	if (key_matches(key, "down")) return HELD_DOWN << 4;
	if (key_matches(key, "left")) return HELD_LEFT << 4;
	if (key_matches(key, "right")) return HELD_RIGHT << 4;
	return 0;
}

fn void key_down(KeyEvent event)
{
	g_state_mutex.lock()!!;
	if (g_client.state == UiState.CONNECTED) g_held |= movement_key(event.key);
	g_state_mutex.unlock();
}

fn void key_up(KeyEvent event)
{
	g_state_mutex.lock()!!;
	g_held &= ~movement_key(event.key);
	g_state_mutex.unlock();
}

fn MoveInput input_direction(uint held)
{
	held |= held >> 4;
	return {
		(held & HELD_RIGHT ? 1 : 0) - (held & HELD_LEFT ? 1 : 0),
		(held & HELD_DOWN ? 1 : 0) - (held & HELD_UP ? 1 : 0),
	};
}

fn gpui::Element render_delays()
{
	int applied = mem::@atomic_load(g_sending_delay_ms);
	gpui::Element status = g_sending_delay.invalid || g_receiving_delay.invalid
		? gpui::textf("Enter a whole number from 0 to %d ms.", shared::MAX_DELAY_MS).text_color(0xFCA5A5FF)
		: gpui::textf("Active: send %d ms, receive %d ms", applied, mem::@atomic_load(g_receiving_delay_ms)).text_color(0xA1A1AAFF);
	return gpui::div().flex().flex_col().gap(4)
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::text("Sending delay (ms)").text_size(12).text_color(0xD4D4D8FF))
			.child(gpui::input("sending-delay").width(68).value(g_sending_delay.value())
				.on_change(&sending_delay_changed).on_submit(&submit_sending_delay)
				.on_focus_changed(&delay_focus_changed)))
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::text("Receiving delay (ms)").text_size(12).text_color(0xD4D4D8FF))
			.child(gpui::input("receiving-delay").width(68).value(g_receiving_delay.value())
				.on_change(&receiving_delay_changed).on_submit(&submit_receiving_delay)
				.on_focus_changed(&delay_focus_changed))
			.child(gpui::button("Apply").flex_none().padding_x(10).height(30).rounded(6)
				.bg(0xE4E4E7FF).text_color(0x18181BFF)
				.hover_bg(0xF4F4F5FF).active_bg(0xD4D4D8FF).on_click(&apply_delays)))
		.child(status.text_size(12));
}

fn void select_mode(Mode mode)
{
	if (mode == g_mode) return;
	g_state_mutex.lock()!!;
	UiState state = g_client.state;
	if (state == UiState.CONNECTING || state == UiState.SWITCHING)
	{
		g_state_mutex.unlock();
		return;
	}
	// Retire the old worker before changing its mode or opening new ENet hosts.
	g_attempt++;
	g_state_mutex.unlock();
	if (g_network_running)
	{
		(void)g_network.join();
		g_network_running = false;
	}
	g_mode = mode;
	if (state == UiState.CONNECTED) { start_connection(); }
	else { (void)gpui::notify(); }
}

fn void select_server() { select_mode(Mode.SERVER); }
fn void select_relay() { select_mode(Mode.RELAY); }
fn void select_adaptive() { select_mode(Mode.ADAPTIVE); }
fn void select_launch_mode() { select_mode(g_launch_mode); }

fn gpui::Element render_mode_selector(bool connected)
{
	gpui::Element choices = gpui::div().flex().flex_wrap(1).gap(4)
		.child(bar_button("Server", g_mode == Mode.SERVER, &select_server))
		.child(bar_button("Relay", g_mode == Mode.RELAY, &select_relay))
		.child(bar_button("Adaptive", g_mode == Mode.ADAPTIVE, &select_adaptive));
	// Preserve access to experimental modes explicitly requested on the command line.
	if (g_launch_mode == Mode.MESH || g_launch_mode == Mode.RANDOM)
	{
		choices = choices.child(bar_button(g_launch_mode == Mode.MESH ? "Mesh" : "Random",
			g_mode == g_launch_mode, &select_launch_mode));
	}
	return gpui::div().flex().flex_col().gap(4)
		.child(gpui::text(connected ? "Mode · changing rejoins this client" : "Movement mode")
			.text_size(12).text_color(0xD4D4D8FF))
		.child(choices);
}

fn void toggle_server_positions()
{
	g_show_server_positions = !g_show_server_positions;
	if (g_last_ui_state == UiState.CONNECTED) focus_world();
	(void)gpui::notify();
}

fn gpui::Element render_server_positions_toggle()
{
	return gpui::checkbox("Show server positions", g_show_server_positions)
		.text_size(12).text_color(0xD4D4D8FF)
		.hover_bg(0x27272AFF).hover_text_color(0xFAFAFAFF)
		.active_bg(0x3F3F46FF).active_text_color(0xFFFFFFFF)
		.on_click(&toggle_server_positions);
}

fn void toggle_diagnostics()
{
	g_show_diagnostics = !g_show_diagnostics;
	if (g_last_ui_state == UiState.CONNECTED) focus_world();
	(void)gpui::notify();
}

fn gpui::Element render_diagnostics_toggle()
{
	return gpui::checkbox("Show peer diagnostics", g_show_diagnostics)
		.text_size(12).text_color(0xD4D4D8FF)
		.hover_bg(0x27272AFF).hover_text_color(0xFAFAFAFF)
		.active_bg(0x3F3F46FF).active_text_color(0xFFFFFFFF)
		.on_click(&toggle_diagnostics);
}

// Compact, optional: routes, RTTs, matched lead, pending previews, corrections and expiries.
fn gpui::Element render_diagnostics(game::SessionStats* stats, float width)
{
	String text = stats.describe(tmem);
	gpui::Element panel = gpui::div().absolute().right(12).top(width < 780 ? 44 : 10).max_width(width - 24).padding_x(10).padding_y(6).rounded(6)
		.bg(0x18181BE6).flex().flex_col().gap(2);
	foreach (line : text.tsplit("\n")) panel = panel.child(gpui::text(line).text_size(11).text_color(0xD4D4D8FF));
	return panel;
}

fn gpui::Element render_form(UiState state, String error)
{
	gpui::Element status;
	if (state == UiState.ERROR && error.len > 0)
	{
		status = gpui::text(error).text_size(13).text_color(0xFCA5A5FF);
	}
	else if (state == UiState.CONNECTING)
	{
		status = gpui::text("Connecting...").text_size(13).text_color(0xA1A1AAFF);
	}
	else
	{
		status = gpui::text("Enter the server address and port.").text_size(13).text_color(0xA1A1AAFF);
	}

	gpui::Element button = gpui::button("Connect");
	if (state != UiState.CONNECTING) button = button.on_click(&connect_clicked);
	button = button.padding(12).rounded(8).bg(0x3B82F6FF).text_color(0xFFFFFFFF)
		.hover_bg(0x2563EBFF).active_bg(0x1D4ED8FF);

	float width = VIEW_WIDTH;
	float height = VIEW_HEIGHT;
	gpui::viewport_size(&width, &height);
	gpui::Element form = gpui::div().width_full().min_height(height).flex().items_center().justify_center().padding(8)
		.child(gpui::div().width_full().max_width(380).flex().flex_col().gap(10).padding(width < 396 ? 12 : 24).rounded(14).bg(0x18181BFF).border(1)
			.border_color(0x3F3F46FF)
			.child(gpui::text("Connect to server").text_size(24).text_color(0xFFFFFFFF))
			.child(gpui::text("Host").text_size(13).text_color(0xD4D4D8FF))
			.child(gpui::input("host").value((String)g_host[:g_host_length]).on_change(&host_changed))
			.child(gpui::text("Port").text_size(13).text_color(0xD4D4D8FF))
			.child(gpui::input("port").value((String)g_port[:g_port_length]).on_change(&port_changed)
				.on_submit(&connect_submitted))
			.child(render_delays())
			.child(render_server_positions_toggle())
			.child(render_mode_selector(false))
			.child(button)
			.child(status));
	return gpui::scroll("connect-form").size_full().scroll_y().bg(0x0B0B0FFF).child(form);
}

const float MARKER_ARROW = 12;

// The direction to an off-screen player as a drawn arrow at the exact angle (a font arrow can only
// show eight directions, and jumps between them as players move).
fn gpui::Element marker_arrow(float dx, float dy)
{
	gpui::Element ink = gpui::drawing().size(MARKER_ARROW, MARKER_ARROW).flex_none();
	netview::Point[5] p;
	if (!netview::pointer(dx, dy, MARKER_ARROW / 2, MARKER_ARROW / 2, MARKER_ARROW - 2, &p)) return ink;
	gpui::Element arrow = gpui::path().stroke(0xFFFFFFFF, 1.6f).move_to(p[0].x, p[0].y);
	for (int k = 1; k < 5; k++) arrow = arrow.line_to(p[k].x, p[k].y);
	return ink.child(arrow);
}

fn bool marker_overlaps(MarkerPosition point, MarkerPosition[] placed)
{
	foreach (other : placed)
	{
		if (math::abs(point.x - other.x) < MARKER_WIDTH + 4 &&
			math::abs(point.y - other.y) < MARKER_HEIGHT + 4) return true;
	}
	return false;
}

fn MarkerPosition marker_position(float dx, float dy, float half_width, float half_height, MarkerPosition[] placed)
{
	float edge_x = math::max(0.0f, half_width - MARKER_WIDTH / 2 - 10);
	float edge_y = math::max(0.0f, half_height - MARKER_HEIGHT / 2 - control_inset());
	if (edge_x == 0 || edge_y == 0) return { };

	float horizontal = math::abs(dx) / edge_x;
	float vertical = math::abs(dy) / edge_y;
	bool side_edge = horizontal >= vertical;
	MarkerPosition projected = side_edge
		? { dx < 0 ? -edge_x : edge_x, dy / horizontal }
		: { dx / vertical, dy < 0 ? -edge_y : edge_y };
	float spacing = side_edge ? MARKER_HEIGHT + 4 : MARKER_WIDTH + 4;
	float limit = side_edge ? edge_y : edge_x;
	for (int offset = 0; offset <= (int)placed.len; offset++)
	{
		for (int sign = 1; sign >= -1; sign -= 2)
		{
			MarkerPosition point = projected;
			float* along_edge = side_edge ? &point.y : &point.x;
			*along_edge += spacing * (float)(sign * offset);
			if (math::abs(*along_edge) <= limit && !marker_overlaps(point, placed)) return point;
		}
	}
	return projected;
}

const uint PATH_DIRECT = 0x34D399FF;
const uint PATH_RELAY = 0x60A5FAFF;
const uint PATH_SERVER = 0xA1A1AAFF;

fn uint path_color(UpdatePath path)
{
	switch (path)
	{
		case DIRECT: return PATH_DIRECT;
		case RELAY: return PATH_RELAY;
		case SERVER: return PATH_SERVER;
	}
}

fn void toggle_paths()
{
	g_show_paths = !g_show_paths;
	focus_world();
	(void)gpui::notify();
}

fn gpui::Element render_paths_toggle()
{
	gpui::Element toggle = gpui::checkbox("Show update paths", g_show_paths)
		.text_size(12).text_color(0xD4D4D8FF)
		.hover_bg(0x27272AFF).hover_text_color(0xFAFAFAFF)
		.active_bg(0x3F3F46FF).active_text_color(0xFFFFFFFF)
		.on_click(&toggle_paths);
	if (!g_show_paths) return toggle;
	return gpui::div().flex().flex_col().gap(4).child(toggle)
		.child(gpui::div().flex().flex_wrap(1).gap(10).padding_left(28)
			.child(path_swatch(PATH_DIRECT, "direct peer"))
			.child(path_swatch(PATH_RELAY, "server relay"))
			.child(path_swatch(PATH_SERVER, "snapshots only")));
}

fn gpui::Element path_swatch(uint color, String text)
{
	return gpui::div().flex().items_center().gap(4)
		.child(gpui::div().size(9, 9).rounded(5).bg(color))
		.child(gpui::text(text).text_size(11).text_color(0xA1A1AAFF));
}

// The path of a remote player as a small dot on its square's corner (legend in the debug panel).
fn gpui::Element path_badge(UpdatePath path, float x, float y)
{
	float half = shared::BOX_SIZE / 2;
	return gpui::div().absolute().left(x + half - 7).top(y - half - 3).size(10, 10).rounded(5)
		.bg(path_color(path)).border(1.5f).border_color(0x111113FF);
}

fn gpui::Element render_world(WorldState* world, Position camera, Position[] positions, UpdatePath[] paths)
{
	gpui::Element view = gpui::div().size_full().relative().overflow_hidden().focus_target("world").focus_tab_stop(true)
		.on_key_down(&key_down)
		.on_key_up(&key_up);

	BoxState* self = game::local_box(world);
	if (!self) return view;

	float width = VIEW_WIDTH;
	float height = VIEW_HEIGHT;
	gpui::viewport_size(&width, &height);
	float center_x = width / 2;
	float center_y = height / 2;
	float origin_x = center_x - camera.x;
	float origin_y = center_y - camera.y;
	view = view.child(shared::grid(width, height, origin_x, origin_y, shared::GRID_STEP))
		.child(gpui::div().absolute().left(origin_x).top(origin_y).size(shared::WORLD_WIDTH, shared::WORLD_HEIGHT)
			.border(1).border_color(0x57575EFF));
	if (g_show_server_positions)
	{
		foreach (&box : world.boxes[:world.count])
		{
			view = view.child(shared::player_ghost(box.color, origin_x + (float)box.x, origin_y + (float)box.y,
				shared::BOX_SIZE));
		}
	}

	MarkerPosition[shared::MAX_CLIENTS] markers;
	int marker_count = 0;
	for (int i = 0; i < world.count; i++)
	{
		BoxState* box = &world.boxes[i];
		if (box.id == self.id) continue;
		float dx = positions[i].x - camera.x;
		float dy = positions[i].y - camera.y;
		float half_box = shared::BOX_SIZE / 2;
		if (math::abs(dx) < center_x + half_box && math::abs(dy) < center_y + half_box)
		{
			view = view.child(shared::player_square(box, center_x + dx, center_y + dy, shared::BOX_SIZE, false));
			if (g_show_paths) view = view.child(path_badge(paths[i], center_x + dx, center_y + dy));
			continue;
		}

		MarkerPosition point = marker_position(dx, dy, center_x, center_y, markers[:marker_count]);
		markers[marker_count++] = point;
		view = view.child(gpui::div().absolute()
			.left(center_x + point.x - MARKER_WIDTH / 2).top(center_y + point.y - MARKER_HEIGHT / 2)
			.size(MARKER_WIDTH, MARKER_HEIGHT).rounded(5).bg(shared::FIELD_BACKGROUND)
			.border(1).border_color(g_show_paths ? path_color(paths[i]) : box.color).center().gap(5)
			.child(marker_arrow(dx, dy))
			.child(gpui::textf("%d", box.id).text_size(11).text_color(0xFFFFFFFF)));
	}

	return view.child(shared::player_square(self, center_x, center_y, shared::BOX_SIZE, true))
		.child(gpui::div().absolute().left(12).top(10).padding_x(8).padding_y(4).rounded(5).bg(shared::FIELD_BACKGROUND)
			.child(gpui::textf("Player %d  ·  %d players  ·  %s%s", self.id, world.count,
				g_last_ui_state == UiState.SWITCHING ? "Switching mode…" :
				g_mode == Mode.SERVER ? "Server · LMP off" : string::tformat("LMP %s", g_mode.name()),
				g_show_debug && g_show_paths && width >= 480 ? string::tformat("  ·  %s", path_summary(world, paths)) : "")
				.text_size(12).text_color(0xD4D4D8FF)))
		.child(gpui::div().absolute().left(0).right(0).top(0).bottom(control_inset()).on_mouse_down(&focus_world));
}

fn float control_inset() => g_show_debug ? CONTROL_PANEL_INSET : CONTROL_BAR_INSET;

fn gpui::Element bar_button(String text, bool on, ClickCallback on_click)
{
	return gpui::button(text).flex_none().padding_x(10).height(28).rounded(6).text_size(12)
		.bg(on ? 0x2563EBFF : 0x18181BF0).text_color(on ? 0xFFFFFFFF : 0xD4D4D8FF)
		.hover_bg(on ? 0x3B82F6FF : 0x27272AFF).on_click(on_click);
}

fn void toggle_debug()
{
	g_show_debug = !g_show_debug;
	if (g_last_ui_state == UiState.CONNECTED) focus_world();
	(void)gpui::notify();
}

// Random motion: the client walks itself around (keys still steer while held).
fn void set_random_motion(bool on)
{
	g_state_mutex.lock()!!;
	if (on && !g_random_motion) g_wander.init(ScriptKind.CONTINUOUS, (ulong)clock::now());
	g_random_motion = on;
	g_state_mutex.unlock();
}

fn void toggle_random_motion()
{
	set_random_motion(!g_random_motion);
	if (g_last_ui_state == UiState.CONNECTED) focus_world();
	(void)gpui::notify();
}

fn String path_summary(WorldState* world, UpdatePath[] paths)
{
	BoxState* self = game::local_box(world);
	int[3] counts;
	for (int i = 0; i < world.count; i++) if (!self || world.boxes[i].id != self.id) counts[paths[i].ordinal]++;
	return string::tformat("%d direct, %d relay, %d server", counts[UpdatePath.DIRECT.ordinal],
		counts[UpdatePath.RELAY.ordinal], counts[UpdatePath.SERVER.ordinal]);
}

fn gpui::Element render()
{
	g_state_mutex.lock()!!;
	UiState state = g_client.state;
	WorldState world = g_client.world;
	Clock now = clock::now();
	Position camera = g_prediction.position;
	Position[shared::MAX_CLIENTS] positions;
	UpdatePath[shared::MAX_CLIENTS] paths;
	for (int i = 0; i < world.count; i++)
	{
		positions[i] = g_display[i];
		paths[i] = g_paths[i];
	}
	game::SessionStats stats = g_stats;
	char[256] error_buffer;
	int error_length = g_client.error_length;
	if (error_length > 0) mem::copy(&error_buffer, &g_client.error, error_length);
	g_state_mutex.unlock();

	if (state == UiState.CONNECTED && g_last_ui_state != UiState.CONNECTED)
	{
		g_focus_pending = true;
		(void)gpui::notify();
	}
	g_last_ui_state = state;
	if (state == UiState.CONNECTED && g_focus_pending)
	{
		if (gpui::focus("world") == 0) g_focus_pending = false;
	}

	if (state == UiState.CONNECTED || state == UiState.SWITCHING)
	{
		float width = VIEW_WIDTH;
		float height = VIEW_HEIGHT;
		gpui::viewport_size(&width, &height);
		gpui::Element controls = gpui::div().absolute().left(12).bottom(8).max_width(width - 24).flex().flex_col().gap(6);
		if (g_show_debug)
		{
			gpui::Element debug = gpui::div().padding_x(10).padding_y(8).rounded(6).bg(0x18181BF0).flex().flex_col().gap(6)
				.child(render_mode_selector(true))
				.child(render_delays())
				.child(render_server_positions_toggle())
				.child(render_paths_toggle())
				.child(render_diagnostics_toggle());
			if (width < 480 && g_show_paths)
			{
				debug = debug.child(gpui::text(path_summary(&world, paths[:world.count])).text_size(11).text_color(0xD4D4D8FF));
			}
			if (height < 360)
			{
				debug = gpui::scroll("client-debug").scroll_y().width(math::min(320.0f, width - 24))
					.height(math::max(64.0f, height - 88)).child(debug);
			}
			controls = controls.child(debug);
		}
		controls = controls.child(gpui::div().flex().gap(6)
			.child(bar_button(g_random_motion ? "● Random motion" : "Random motion", g_random_motion, &toggle_random_motion))
			.child(bar_button(g_show_debug ? "Debug ▾" : "Debug ▸", g_show_debug, &toggle_debug)));
		gpui::Element view = gpui::div().size_full().relative().overflow_hidden()
			.child(render_world(&world, camera, positions[:world.count], paths[:world.count]));
		if (g_show_diagnostics) view = view.child(render_diagnostics(&stats, width));
		return view.child(controls);
	}
	return render_form(state, (String)error_buffer[:error_length]);
}

fn int main(String[] args)
{
	if (enet::enet_initialize() != 0) return 1;
	defer enet::enet_deinitialize();
	if (args.len == 4 && args[1] == "--probe") return probe(args[2], args[3].to_int() ?? 0);
	g_state_mutex.init()!!;
	g_client.state = UiState.DISCONNECTED;

	String host       = shared::DEFAULT_HOST;
	String port       = string::tformat("%d", shared::DEFAULT_PORT);
	bool auto_connect = false;
	bool random_motion = false;
	shared::WindowGeometry geometry;
	int positional    = 0;
	for (int i = 1; i < (int)args.len; i++)
	{
		if (args[i] == "--mode" && i + 1 < (int)args.len)
		{
			if (!game::parse_mode(args[++i], &g_mode)) io::eprintfn("Unknown mode %s; using %s.", args[i], g_mode.name());
			continue;
		}
		if (args[i] == "--random-motion")
		{
			random_motion = true;
			continue;
		}
		if (args[i] == "--no-lmp")
		{
			g_mode = Mode.SERVER;
			continue;
		}
		if (args[i] == "--spatial")
		{
			g_spatial = true;
			continue;
		}
		if (args[i] == "--connect")
		{
			auto_connect = true;
			continue;
		}
		if (args[i] == "--window")
		{
			if (!shared::parse_window_geometry(args, i, &geometry))
			{
				io::eprintn("Invalid --window; expected --window <x> <y> <width> <height>.");
				return 1;
			}
			i += 4;
			continue;
		}
		if (positional == 0)
		{
			host = args[i];
		}
		else if (positional == 1)
		{
			port = args[i];
		}
		positional++;
	}
	copy_buffer(g_host[..], &g_host_length, host);
	copy_buffer(g_port[..], &g_port_length, port);
	g_launch_mode = g_mode;
	if (random_motion) set_random_motion(true);
	if (auto_connect) connect_clicked();

	(void)gpui::run(
		{
			.title = "LMP Client",
			.width = geometry.set ? geometry.width : (float)VIEW_WIDTH,
			.height = geometry.set ? geometry.height : (float)VIEW_HEIGHT,
			.render = &render,
			.has_position = geometry.set,
			.left = geometry.left,
			.top = geometry.top,
		}
	);
	g_state_mutex.lock()!!;
	g_stop = true;
	g_state_mutex.unlock();
	if (g_network_running) (void)g_network.join();
	return 0;
}
