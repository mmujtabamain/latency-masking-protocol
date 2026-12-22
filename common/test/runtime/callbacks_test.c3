module test_callbacks;

import gpui::abi;
import gpui::runtime;

int g_clicks;
int g_changes;
int g_key_events;
String g_last_value;
String g_last_key;
bool g_last_key_held;
bool g_last_key_shift;

fn void bump_click()
{
	g_clicks++;
}

fn void record_change(String value)
{
	g_changes++;
	g_last_value = value;
}

fn void record_key(KeyEvent event)
{
	g_key_events++;
	g_last_key = event.key;
	g_last_key_held = event.is_held;
	g_last_key_shift = event.shift;
}

fn void clicks_dispatch_and_stale_tokens_are_ignored() @test
{
	defer runtime::callbacks_dispose();

	runtime::callbacks_begin();
	ulong first = runtime::register_click(&bump_click);
	runtime::callbacks_commit();

	assert(runtime::callbacks_dispatch_click(first) == 0);
	assert(g_clicks == 1);

	runtime::callbacks_begin();
	ulong second = runtime::register_click(&bump_click);
	runtime::callbacks_commit();

	assert(second != first);
	assert(runtime::callbacks_dispatch_click(first) == 0);
	assert(g_clicks == 1);
	assert(runtime::callbacks_dispatch_click(second) == 0);
	assert(g_clicks == 2);

	runtime::callbacks_begin();
	runtime::callbacks_commit();

	assert(runtime::callbacks_dispatch_click(second) == 0);
	assert(g_clicks == 2);
}

fn void change_events_dispatch_utf8_values() @test
{
	defer runtime::callbacks_dispose();

	runtime::callbacks_begin();
	ulong token = runtime::register_change(&record_change);
	runtime::callbacks_commit();

	char* text = "héllo";
	abi::NativeControlEvent event = {
		.kind = abi::EVENT_INPUT_CHANGED,
		.flags = 0,
		.reserved = 0,
		.revision = 1,
		.data = text,
		.data_length = 6,
		.reserved2 = 0,
	};

	assert(runtime::callbacks_dispatch_control(token, &event) == 0);
	assert(g_changes == 1);
	assert(g_last_value.len == 6);
	assert(g_last_value[1] == (char)0xC3);
	assert(g_last_value[2] == (char)0xA9);
}

fn void key_events_dispatch_key_and_modifiers() @test
{
	defer runtime::callbacks_dispose();

	runtime::callbacks_begin();
	ulong token = runtime::register_key(&record_key);
	runtime::callbacks_commit();

	char* key = "w";
	abi::NativeControlEvent event = {
		.kind = abi::EVENT_KEY_DOWN,
		.flags = 0x04 | 0x20,
		.reserved = 0,
		.revision = 1,
		.data = key,
		.data_length = 1,
		.reserved2 = 0,
	};

	assert(runtime::callbacks_dispatch_control(token, &event) == 0);
	assert(g_key_events == 1);
	assert(g_last_key == "w");
	assert(g_last_key_held);
	assert(g_last_key_shift);

	event.kind = abi::EVENT_KEY_UP;
	event.flags = 0;
	assert(runtime::callbacks_dispatch_control(token, &event) == 0);
	assert(g_key_events == 2);
	assert(!g_last_key_held);
	assert(!g_last_key_shift);
}
ulong g_payload;
int g_payload_count;

fn void record_payload(ulong payload)
{
	g_payload = payload;
	g_payload_count++;
}

fn void payload_callbacks_dispatch() @test
{
	defer runtime::callbacks_dispose();

	runtime::callbacks_begin();
	ulong token = runtime::register_click_payload(&record_payload, 4242);
	runtime::callbacks_commit();

	assert(runtime::callbacks_dispatch_click(token) == 0);
	assert(g_payload_count == 1);
	assert(g_payload == 4242);
}