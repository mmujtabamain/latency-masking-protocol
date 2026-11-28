module windowsdemo;

import gpui;

fn void open_second()
{
	gpui::open_window({
		.title = "Second Window",
		.width = 420,
		.height = 280,
		.render = &render_second,
	});
}

fn void close_second()
{
	gpui::close_active_window();
}

fn gpui::Element render_second()
{
	return gpui::div()
		.size_full()
		.flex()
		.flex_col()
		.items_center()
		.justify_center()
		.gap(16)
		.bg(0x27272AFF)
		.children({
			gpui::text("Second window").text_size(24).text_color(0xFFFFFFFF),
			gpui::button("Close").on_click(&close_second),
		});
}

fn gpui::Element render_main()
{
	return gpui::div()
		.size_full()
		.flex()
		.flex_col()
		.items_center()
		.justify_center()
		.gap(16)
		.bg(0x18181BFF)
		.children({
			gpui::text("Main window").text_size(24).text_color(0xFFFFFFFF),
			gpui::button("Open second window").on_click(&open_second),
		});
}

fn void main()
{
	gpui::run({
		.title = "Windows",
		.width = 640,
		.height = 420,
		.render = &render_main,
	});
}
