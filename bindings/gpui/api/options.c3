module gpui;

alias RenderFn = fn Element();

struct AppOptions
{
	String title;
	float width;
	float height;
	RenderFn render;
	// When set, the host opens the window at (left, top) instead of centering it.
	bool has_position;
	float left;
	float top;
}

fn int run(AppOptions options)
{
	return runtime::run(options);
}

fn int open_window(AppOptions options)
{
	return runtime::open_window(options);
}


fn int close_window(ulong window_id)
{
	return runtime::close_window(window_id);
}

fn int close_active_window()
{
	return runtime::close_active_window();
}
fn int notify()
{
	return runtime::notify();
}

fn int notify_window(ulong window_id)
{
	return runtime::notify_window(window_id);
}

// The native host reports the current size during a render callback.
fn void viewport_size(float* width, float* height)
{
	runtime::viewport_size(width, height);
}
