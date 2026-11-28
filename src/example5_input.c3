module inputdemo;

import gpui;
import std::core::mem;

char[128] g_value;
int g_value_length;

fn void username_changed(String value)
{
	int length = (int)value.len;
	if (length > 127) length = 127;
	if (length > 0) mem::copy(&g_value, value.ptr, length);
	g_value_length = length;
	gpui::notify();
}

fn gpui::Element render()
{
	String value = (String)g_value[:g_value_length];
	return gpui::div()
		.size_full()
		.flex()
		.flex_col()
		.gap(12)
		.padding(24)
		.bg(0x18181BFF)
		.children({
			gpui::text("Username").text_size(20).text_color(0xFFFFFFFF),
			gpui::input("username")
				.value("alice")
				.placeholder("Enter username")
				.on_change(&username_changed),
			gpui::textf("Hello, %s", value).text_color(0xA1A1AAFF),
		});
}

fn void main()
{
	gpui::run({
		.title = "Input",
		.width = 640,
		.height = 320,
		.render = &render,
	});
}
