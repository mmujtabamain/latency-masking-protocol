module client;

import gpui;
import shared;
import shared::http;
import std::core::mem;
import std::io;
import std::net::tcp;
import std::thread;
import std::time;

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

struct ClientState
{
	UiState state;
	int self_id;
	int count;
	BoxState[shared::MAX_CLIENTS] boxes;
	char[256] error;
	int error_length;
}

struct WorkerArg
{
	uint attempt;
}

Mutex g_state_mutex;
ClientState g_client;
uint g_attempt;
uint g_held;
bool g_stop;
bool g_focus_pending;
UiState g_last_ui_state;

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
	if (g_attempt != attempt)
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

fn void set_world(WorldState* world, uint attempt)
{
	g_state_mutex.lock()!!;
	if (g_attempt != attempt)
	{
		g_state_mutex.unlock();
		return;
	}
	g_client.state = UiState.CONNECTED;
	g_client.self_id = world.self_id;
	g_client.count = world.count;
	for (int i = 0; i < world.count; i++) g_client.boxes[i] = world.boxes[i];
	g_state_mutex.unlock();
	(void)gpui::notify();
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
	bool current = g_attempt == attempt;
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

fn void connect_clicked()
{
	g_state_mutex.lock()!!;
	UiState state = g_client.state;
	g_state_mutex.unlock();
	if (state == UiState.CONNECTING) return;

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

	g_stop = false;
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

fn void input_direction(int* dx, int* dy)
{
	g_state_mutex.lock()!!;
	uint held = g_held;
	g_state_mutex.unlock();
	*dx = (held & HELD_RIGHT ? 1 : 0) - (held & HELD_LEFT ? 1 : 0);
	*dy = (held & HELD_DOWN ? 1 : 0) - (held & HELD_UP ? 1 : 0);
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
		if (!http::request(&socket, "POST", "/join", "", buffer[..], &response) || response.status != 200)
		{
			set_error("The server rejected the join request.", attempt);
			(void)socket.close();
			return 0;
		}

		WorldState world;
		if (!shared::wire_decode_state(response.body, &world) || world.self_id == 0)
		{
			set_error("The server returned an invalid world.", attempt);
			(void)socket.close();
			return 0;
		}

		int self_id = world.self_id;
		set_world(&world, attempt);

		while (!g_stop && attempt_is_current(attempt))
		{
			int dx;
			int dy;
			input_direction(&dx, &dy);
			String body = shared::wire_encode_input(self_id, dx, dy);
			if (!http::request(&socket, "POST", "/input", body, buffer[..], &response))
			{
				set_error("Connection to the server was lost.", attempt);
				break;
			}
			if (response.status != 200 || !shared::wire_decode_state(response.body, &world))
			{
				set_error("The server returned an invalid world.", attempt);
				break;
			}
			set_world(&world, attempt);
			(void)thread::sleep_ms(33);
		}

		(void)socket.close();
		if (!g_stop) set_error("Connection to the server was lost.", attempt);
	};
	return 0;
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
			.child(button)
			.child(status));
}

fn gpui::Element render_world(WorldState* world)
{
	gpui::Element[shared::MAX_CLIENTS + 1] children;
	int count = 0;

	children[count++] = gpui::textf("Client %d  ·  %d box(es)  ·  WASD / arrows", world.self_id, world.count)
		.absolute()
		.left(16)
		.top(12)
		.text_size(14)
		.text_color(0xA1A1AAFF);

	for (int i = 0; i < world.count; i++)
	{
		BoxState* box = &world.boxes[i];
		bool own      = box.id == world.self_id;
		float left    = (float)(box.x - shared::BOX_SIZE / 2);
		float top     = (float)(box.y - shared::BOX_SIZE / 2);
		gpui::Element element = gpui::div().absolute().left(left).top(top).size(shared::BOX_SIZE, shared::BOX_SIZE)
			.rounded(9)
			.bg(box.color)
			.flex()
			.items_center()
			.justify_center()
			.child(gpui::textf("%d", box.id).text_size(13).text_color(0xFFFFFFFF));
		if (own) element = element.border(3).border_color(0xFFFFFFFF);
		children[count++] = element;
	}

	gpui::Element world_view = gpui::div().size_full().focus_target("world").focus_tab_stop(false)
		.on_key_down(&key_down)
		.on_key_up(&key_up)
		.children(children[:count]);

	return gpui::div().size_full().bg(0x0B0B0FFF).child(world_view);
}

fn gpui::Element render()
{
	g_state_mutex.lock()!!;
	UiState state = g_client.state;
	WorldState world;
	world.self_id = g_client.self_id;
	world.count = g_client.count;
	for (int i = 0; i < g_client.count; i++) world.boxes[i] = g_client.boxes[i];
	char[256] error_buffer;
	int error_length = g_client.error_length;
	if (error_length > 0) mem::copy(&error_buffer, &g_client.error, error_length);
	g_state_mutex.unlock();

	if (state == UiState.CONNECTED && g_last_ui_state != UiState.CONNECTED) g_focus_pending = true;
	g_last_ui_state = state;
	if (state == UiState.CONNECTED && g_focus_pending)
	{
		if (gpui::focus("world") == 0) g_focus_pending = false;
	}

	if (state == UiState.CONNECTED) return render_world(&world);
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
	if (auto_connect) connect_clicked();

	(void)gpui::run(
		{
			.title = "LMP Client",
			.width = shared::WORLD_WIDTH,
			.height = shared::WORLD_HEIGHT + 40,
			.render = &render,
		}
	);
	g_stop = true;
}
