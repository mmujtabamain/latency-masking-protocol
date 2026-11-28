module gpui::runtime;

import gpui::abi;
import std::core::mem;

alias ClickCallback = fn void();
alias ClickPayloadCallback = fn void(ulong payload);
alias ChangeCallback = fn void(String value);
alias SubmitCallback = fn void(String value);
alias FocusChangedCallback = fn void(bool focused);
alias KeyCallback = fn void(KeyEvent event);

struct KeyEvent
{
	String key;
	bool ctrl;
	bool alt;
	bool shift;
	bool cmd;
	bool is_held;
}

enum CallbackKind : ushort
{
	CLICK,
	CLICK_PAYLOAD,
	CHANGE,
	SUBMIT,
	KEY,
	FOCUS_CHANGED,
}

union CallbackFn
{
	ClickCallback click;
	ClickPayloadCallback click_payload;
	ChangeCallback change;
	SubmitCallback submit;
	KeyCallback key;
	FocusChangedCallback focus_changed;
}

struct CallbackEntry
{
	ulong id;
	CallbackKind kind;
	CallbackFn callback;
	ulong payload;
}

CallbackEntry* g_pending;
int g_pending_length;
int g_pending_capacity;

CallbackEntry* g_live;
int g_live_length;
int g_live_capacity;

ulong g_next_callback_id = 1;

fn void callbacks_begin()
{
	g_pending_length = 0;
}

fn int find_live(ulong id)
{
	int low  = 0;
	int high = g_live_length - 1;
	while (low <= high)
	{
		int middle      = (low + high) / 2;
		ulong candidate = g_live[middle].id;
		if (candidate == id) return middle;
		if (candidate < id)
		{
			low = middle + 1;
		}
		else
		{
			high = middle - 1;
		}
	}
	return -1;
}

fn void ensure_callbacks(int needed)
{
	if (needed <= g_pending_capacity) return;
	int capacity = g_pending_capacity < 16 ? 16 : g_pending_capacity;
	while (capacity < needed) capacity *= 2;
	g_pending = (CallbackEntry*)mem::realloc(g_pending, (usz)capacity * CallbackEntry::size);
	g_pending_capacity = capacity;
}

fn ulong register_callback(CallbackKind kind, CallbackFn callback, ulong payload = 0)
{
	ensure_callbacks(g_pending_length + 1);
	ulong id = g_next_callback_id++;
	g_pending[g_pending_length] = { .id = id, .kind = kind, .callback = callback, .payload = payload };
	g_pending_length++;
	return id;
}

fn ulong register_click(ClickCallback callback)
{
	return register_callback(CallbackKind.CLICK, { .click = callback });
}

fn ulong register_click_payload(ClickPayloadCallback callback, ulong payload)
{
	return register_callback(CallbackKind.CLICK_PAYLOAD, { .click_payload = callback }, payload);
}

fn ulong register_change(ChangeCallback callback)
{
	return register_callback(CallbackKind.CHANGE, { .change = callback });
}

fn ulong register_submit(SubmitCallback callback)
{
	return register_callback(CallbackKind.SUBMIT, { .submit = callback });
}

fn ulong register_key(KeyCallback callback)
{
	return register_callback(CallbackKind.KEY, { .key = callback });
}

fn ulong register_focus_changed(FocusChangedCallback callback)
{
	return register_callback(CallbackKind.FOCUS_CHANGED, { .focus_changed = callback });
}

fn void callbacks_commit()
{
	CallbackEntry* previous_live = g_live;
	int previous_live_capacity   = g_live_capacity;

	g_live = g_pending;
	g_live_length = g_pending_length;
	g_live_capacity = g_pending_capacity;

	g_pending = previous_live;
	g_pending_length = 0;
	g_pending_capacity = previous_live_capacity;
}

fn int callbacks_dispatch_click(ulong token)
{
	int index = find_live(token);
	if (index < 0) return 0;
	CallbackEntry* entry = &g_live[index];
	switch (entry.kind)
	{
		case CallbackKind.CLICK:
			entry.callback.click();
		case CallbackKind.CLICK_PAYLOAD:
			entry.callback.click_payload(entry.payload);
		default:
	}
	return 0;
}

fn String control_text(abi::NativeControlEvent* event)
{
	if (!event.data || event.data_length <= 0) return "";
	return (String)event.data[:event.data_length];
}

fn void dispatch_key(CallbackEntry* entry, abi::NativeControlEvent* event, bool pressed)
{
	if (entry.kind != CallbackKind.KEY) return;
	ushort flags = event.flags;
	KeyEvent key = {
		.key = control_text(event),
		.ctrl = (flags & 0x01) != 0,
		.alt = (flags & 0x02) != 0,
		.shift = (flags & 0x04) != 0,
		.cmd = (flags & 0x08) != 0,
		.is_held = pressed && (flags & 0x20) != 0,
	};
	entry.callback.key(key);
}

fn int callbacks_dispatch_control(ulong token, abi::NativeControlEvent* event)
{
	if (event.kind == abi::EVENT_MOUSE_DOWN || event.kind == abi::EVENT_MOUSE_UP)
	{
		return callbacks_dispatch_click(token);
	}

	int index = find_live(token);
	if (index < 0) return 0;
	CallbackEntry* entry = &g_live[index];

	if (event.kind == abi::EVENT_KEY_DOWN)
	{
		dispatch_key(entry, event, true);
		return 0;
	}
	if (event.kind == abi::EVENT_KEY_UP)
	{
		dispatch_key(entry, event, false);
		return 0;
	}

	switch (event.kind)
	{
		case abi::EVENT_INPUT_CHANGED:
			if (entry.kind == CallbackKind.CHANGE)
			{
				entry.callback.change(control_text(event));
			}
		case abi::EVENT_INPUT_SUBMITTED:
			if (entry.kind == CallbackKind.SUBMIT)
			{
				entry.callback.submit(control_text(event));
			}
		case abi::EVENT_INPUT_FOCUS_CHANGED:
			if (entry.kind == CallbackKind.FOCUS_CHANGED)
			{
				entry.callback.focus_changed((event.flags & 1) != 0);
			}
		default:
	}
	return 0;
}

fn void callbacks_dispose()
{
	mem::free(g_pending);
	mem::free(g_live);
	g_pending = null;
	g_live = null;
	g_pending_length = 0;
	g_pending_capacity = 0;
	g_live_length = 0;
	g_live_capacity = 0;
	g_next_callback_id = 1;
}
