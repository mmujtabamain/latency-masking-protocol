module client;

import gpui;
import shared;
import shared::http;
import std::core::mem;
import std::io;
import std::math;
import std::net::tcp;
import std::thread;
import std::time;
import std::time::clock;

enum UiState
{
	DISCONNECTED,
	CONNECTING,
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
const int CONTROL_PANEL_INSET = 96;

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
Clock g_next_input;
MoveInput g_velocity;
WorldMotion g_remote_motion;
Clock g_last_snapshot;
uint g_attempt;
uint g_held;
bool g_stop;
bool g_focus_pending;
bool g_show_server_positions;
UiState g_last_ui_state;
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

fn BoxState* local_box(WorldState* world)
{
	int index = world.box_index(world.self_id);
	return index < 0 ? null : &world.boxes[index];
}

fn bool set_world(WorldState* world, uint attempt, int acknowledged = 0)
{
	BoxState* self = local_box(world);
	if (!self) return false;

	g_state_mutex.lock()!!;
	if (g_stop || g_attempt != attempt)
	{
		g_state_mutex.unlock();
		return false;
	}
	Clock now = clock::now();
	// Give individual deltas time to blend across the network and render ticks.
	NanoDuration interpolation = 2 * INPUT_INTERVAL;
	if (g_client.state == UiState.CONNECTED)
	{
		g_prediction.reconcile(self.x, self.y, acknowledged, now);
		// Match the snapshot cadence, including the configured request delays.
		NanoDuration longest = time::ms(shared::CLIENT_TIMEOUT_MS).to_nano();
		interpolation = math::max(interpolation, math::min(now - g_last_snapshot, longest));
	}
	else
	{
		g_prediction.reset(self.x, self.y, now);
		g_next_input = now;
		g_velocity = {};
		g_remote_motion = {};
	}
	g_remote_motion.update(world, now, interpolation);
	g_last_snapshot = now;
	g_client.world = *world;
	g_client.state = UiState.CONNECTED;
	g_state_mutex.unlock();
	(void)gpui::notify();
	return true;
}

fn void set_connecting(uint attempt)
{
	g_state_mutex.lock()!!;
	if (g_attempt == attempt)
	{
		g_client.state = UiState.CONNECTING;
		g_client.error_length = 0;
	}
	g_state_mutex.unlock();
	(void)gpui::notify();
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

fn bool store_sending_delay()
{
	int delay = g_sending_delay.milliseconds();
	g_sending_delay.invalid = delay < 0;
	if (g_sending_delay.invalid) return false;
	mem::@atomic_store(g_sending_delay_ms, delay);
	return true;
}

fn void focus_world()
{
	(void)gpui::focus("world");
}

fn void apply_sending_delay()
{
	if (store_sending_delay() && g_last_ui_state == UiState.CONNECTED) focus_world();
	(void)gpui::notify();
}

fn void submit_sending_delay(String value)
{
	sending_delay_changed(value);
	apply_sending_delay();
}

fn void sending_delay_focus_changed(bool focused)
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
	if (state == UiState.CONNECTING) return;
	if (!store_sending_delay())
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

	g_state_mutex.lock()!!;
	g_attempt++;
	g_held = 0;
	uint attempt = g_attempt;
	g_state_mutex.unlock();
	set_connecting(attempt);

	WorkerArg* arg = (WorkerArg*)mem::malloc(WorkerArg::size);
	arg.attempt = attempt;
	Thread worker;
	if (catch err = worker.create(&network_thread, arg))
	{
		mem::free(arg);
		set_error("Could not start the network thread.", attempt);
		return;
	}
	(void)worker.detach();
}

fn void connect_submitted(String value)
{
	connect_clicked();
}

fn void key_down(KeyEvent event)
{
	g_state_mutex.lock()!!;
	if (g_client.state == UiState.CONNECTED)
	{
		if (key_matches(event.key, "w") || key_matches(event.key, "up")) g_held |= HELD_UP;
		if (key_matches(event.key, "s") || key_matches(event.key, "down")) g_held |= HELD_DOWN;
		if (key_matches(event.key, "a") || key_matches(event.key, "left")) g_held |= HELD_LEFT;
		if (key_matches(event.key, "d") || key_matches(event.key, "right")) g_held |= HELD_RIGHT;
	}
	g_state_mutex.unlock();
}

fn void key_up(KeyEvent event)
{
	g_state_mutex.lock()!!;
	if (key_matches(event.key, "w") || key_matches(event.key, "up")) g_held &= ~HELD_UP;
	if (key_matches(event.key, "s") || key_matches(event.key, "down")) g_held &= ~HELD_DOWN;
	if (key_matches(event.key, "a") || key_matches(event.key, "left")) g_held &= ~HELD_LEFT;
	if (key_matches(event.key, "d") || key_matches(event.key, "right")) g_held &= ~HELD_RIGHT;
	g_state_mutex.unlock();
}

fn MoveInput input_direction(uint held)
{
	return {
		(held & HELD_RIGHT ? 1 : 0) - (held & HELD_LEFT ? 1 : 0),
		(held & HELD_DOWN ? 1 : 0) - (held & HELD_UP ? 1 : 0),
	};
}

fn int animation_thread(void* argument)
{
	Clock last_frame = clock::now();
	while (true)
	{
		(void)thread::sleep_ms(16);
		Clock now = clock::now();
		g_state_mutex.lock()!!;
		bool stop = g_stop;
		bool connected = g_client.state == UiState.CONNECTED;
		if (connected && now >= g_next_input)
		{
			// Skip missed ticks after a stall so a held key cannot cause a burst of movement.
			g_next_input = now + INPUT_INTERVAL - (now - g_next_input) % INPUT_INTERVAL;
			g_velocity = ease_velocity(g_velocity, input_direction(g_held));
			int delay = mem::@atomic_load(g_sending_delay_ms);
			g_prediction.push(g_velocity, now, time::ms(delay));
		}
		bool redraw = connected && (g_prediction.needs_frame(last_frame) || last_frame < g_remote_motion.active_until);
		g_state_mutex.unlock();
		if (stop) break;
		if (redraw) (void)gpui::notify();
		last_frame = now;
	}
	return 0;
}

fn bool send_world_request(tcp::TcpSocket* socket, String path, String body, char[] buffer,
	http::Response* response, uint attempt)
{
	int delay = mem::@atomic_load(g_sending_delay_ms);
	if (delay > 0) (void)thread::sleep_ms(delay);
	if (!attempt_is_current(attempt)) return false;
	return http::request(socket, "POST", path, body, buffer, response);
}

fn bool synchronize_inputs(tcp::TcpSocket* socket, char[] buffer, WorldState* world,
	long* sent, long* applied, uint attempt)
{
	@pool()
	{
		MoveInput[shared::MAX_INPUT_BATCH] inputs;
		g_state_mutex.lock()!!;
		int outstanding = (int)(*sent - *applied);
		int count = g_prediction.copy_ready(inputs[..], outstanding, clock::now());
		g_state_mutex.unlock();

		String body = count == 0 ? string::tformat("%d", world.self_id)
			: shared::wire_encode_input(world.self_id, inputs[:count]);
		http::Response response;
		if (!attempt_is_current(attempt)) return false;
		if (!http::request(socket, "POST", "/motion", body, buffer, &response))
		{
			set_error("Connection to the server was lost.", attempt);
			return false;
		}
		*sent += count;
		long acknowledged;
		if (response.status != 200 || !shared::wire_decode_update(response.body, world, &acknowledged)
			|| acknowledged < *applied || acknowledged > *sent
			|| !set_world(world, attempt, (int)(acknowledged - *applied)))
		{
			set_error("The server returned an invalid world.", attempt);
			return false;
		}
		*applied = acknowledged;
		return true;
	};
}

fn int network_thread(void* argument)
{
	@pool_init(mem, 1 << 16)
	{
		WorkerArg* worker_arg = (WorkerArg*)argument;
		uint attempt          = worker_arg.attempt;
		mem::free(worker_arg);

		tcp::TcpSocket? connected = tcp::connect(
			(String)g_connect_host[:g_connect_host_length],
			g_connect_port,
			time::sec(3)
		);
		if (catch err = connected)
		{
			set_error("Could not connect to the server.", attempt);
			return 0;
		}
		tcp::TcpSocket socket = connected;

		char[http::MAX_HEADER * 2] buffer;
		http::Response response;
		if (!send_world_request(&socket, "/join", "", buffer[..], &response, attempt) || response.status != 200)
		{
			set_error("The server rejected the join request.", attempt);
			(void)socket.close();
			return 0;
		}

		WorldState world;
		if (!shared::wire_decode_state(response.body, &world) || world.self_id == 0 || !set_world(&world, attempt))
		{
			set_error("The server returned an invalid world.", attempt);
			(void)socket.close();
			return 0;
		}

		long sent = 0;
		long applied = 0;

		while (attempt_is_current(attempt))
		{
			if (!synchronize_inputs(&socket, buffer[..], &world, &sent, &applied, attempt)) break;
			(void)thread::sleep_ms(16);
		}

		(void)socket.close();
	};
	return 0;
}

fn gpui::Element render_sending_delay()
{
	int applied = mem::@atomic_load(g_sending_delay_ms);
	gpui::Element status = g_sending_delay.invalid
		? gpui::textf("Enter a whole number from 0 to %d ms.", shared::MAX_DELAY_MS).text_color(0xFCA5A5FF)
		: gpui::textf("Active delay %d ms", applied).text_color(0xA1A1AAFF);
	return gpui::div().flex().flex_col().gap(4)
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::text("Sending delay (ms)").text_size(12).text_color(0xD4D4D8FF))
			.child(gpui::input("sending-delay").width(68).value(g_sending_delay.value())
				.on_change(&sending_delay_changed).on_submit(&submit_sending_delay)
				.on_focus_changed(&sending_delay_focus_changed))
			.child(gpui::button("Apply").flex_none().padding_x(10).height(30).rounded(6)
				.bg(0xE4E4E7FF).text_color(0x18181BFF).on_click(&apply_sending_delay)))
		.child(status.text_size(12));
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
		.text_size(12).text_color(0xD4D4D8FF).on_click(&toggle_server_positions);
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
	button = button.padding(12).rounded(8).bg(0x3B82F6FF).text_color(0xFFFFFFFF);

	return gpui::div().size_full().flex().items_center().justify_center().bg(0x0B0B0FFF)
		.child(gpui::div().width(380).flex().flex_col().gap(10).padding(24).rounded(14).bg(0x18181BFF).border(1)
			.border_color(0x3F3F46FF)
			.child(gpui::text("Connect to server").text_size(24).text_color(0xFFFFFFFF))
			.child(gpui::text("Host").text_size(13).text_color(0xD4D4D8FF))
			.child(gpui::input("host").value((String)g_host[:g_host_length]).on_change(&host_changed))
			.child(gpui::text("Port").text_size(13).text_color(0xD4D4D8FF))
			.child(gpui::input("port").value((String)g_port[:g_port_length]).on_change(&port_changed)
				.on_submit(&connect_submitted))
			.child(render_sending_delay())
			.child(render_server_positions_toggle())
			.child(button)
			.child(status));
}

fn String marker_direction(float x, float y)
{
	float horizontal = math::abs(x);
	float vertical = math::abs(y);
	if (vertical < horizontal * 0.414) return x < 0 ? "←" : "→";
	if (horizontal < vertical * 0.414) return y < 0 ? "↑" : "↓";
	if (y < 0) return x < 0 ? "↖" : "↗";
	return x < 0 ? "↙" : "↘";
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
	float edge_y = math::max(0.0f, half_height - MARKER_HEIGHT / 2 - CONTROL_PANEL_INSET);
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

fn gpui::Element render_world(WorldState* world, Position camera, Position[] positions)
{
	gpui::Element view = gpui::div().size_full().relative().overflow_hidden().focus_target("world").focus_tab_stop(true)
		.on_key_down(&key_down)
		.on_key_up(&key_up);

	BoxState* self = local_box(world);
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
			continue;
		}

		MarkerPosition point = marker_position(dx, dy, center_x, center_y, markers[:marker_count]);
		markers[marker_count++] = point;
		view = view.child(gpui::div().absolute()
			.left(center_x + point.x - MARKER_WIDTH / 2).top(center_y + point.y - MARKER_HEIGHT / 2)
			.size(MARKER_WIDTH, MARKER_HEIGHT).rounded(5).bg(shared::FIELD_BACKGROUND)
			.border(1).border_color(box.color).center()
			.child(gpui::textf("%s %d", marker_direction(dx, dy), box.id).text_size(11).text_color(0xFFFFFFFF)));
	}

	return view.child(shared::player_square(self, center_x, center_y, shared::BOX_SIZE, true))
		.child(gpui::div().absolute().left(12).top(10).padding_x(8).padding_y(4).rounded(5).bg(shared::FIELD_BACKGROUND)
			.child(gpui::textf("Client %d  ·  %d connected  ·  WASD / arrows", self.id, world.count)
				.text_size(12).text_color(0xD4D4D8FF)))
		.child(gpui::div().absolute().left(0).right(0).top(0).bottom(CONTROL_PANEL_INSET).on_mouse_down(&focus_world));
}

fn gpui::Element render()
{
	g_state_mutex.lock()!!;
	UiState state = g_client.state;
	WorldState world = g_client.world;
	Clock now = clock::now();
	Position camera = g_prediction.position_at(now);
	Position[shared::MAX_CLIENTS] positions;
	for (int i = 0; i < world.count; i++) positions[i] = g_remote_motion.boxes[i].position_at(now);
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

	if (state == UiState.CONNECTED)
	{
		return gpui::div().size_full().relative().overflow_hidden()
			.child(render_world(&world, camera, positions[:world.count]))
			.child(gpui::div().absolute().left(12).bottom(8).padding_x(10).padding_y(6).rounded(6)
				.bg(0x18181BFF).flex().flex_col().gap(6)
				.child(render_sending_delay())
				.child(render_server_positions_toggle()));
	}
	return render_form(state, (String)error_buffer[:error_length]);
}

fn void main(String[] args)
{
	g_state_mutex.init()!!;
	g_client.state = UiState.DISCONNECTED;

	String host       = shared::DEFAULT_HOST;
	String port       = string::tformat("%d", shared::DEFAULT_PORT);
	bool auto_connect = false;
	int positional    = 0;
	for (int i = 1; i < (int)args.len; i++)
	{
		if (args[i] == "--connect")
		{
			auto_connect = true;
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
	Thread animator;
	if (catch err = animator.create(&animation_thread, null))
	{
		io::eprintn("Could not start the client animation thread.");
		return;
	}
	if (auto_connect) connect_clicked();

	(void)gpui::run(
		{
			.title = "LMP Client",
			.width = VIEW_WIDTH,
			.height = VIEW_HEIGHT,
			.render = &render,
		}
	);
	g_state_mutex.lock()!!;
	g_stop = true;
	g_state_mutex.unlock();
	(void)animator.join();
}
