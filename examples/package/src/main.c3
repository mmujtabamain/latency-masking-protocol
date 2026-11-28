module package_demo;

import gpui;

fn gpui::Element render()
{
	return gpui::div()
		.size_full()
		.flex()
		.items_center()
		.justify_center()
		.bg(0x18181BFF)
		.child(gpui::text("Packaged GPUI").text_size(32).text_color(0xFFFFFFFF));
}

fn void main()
{
	gpui::run({
		.title = "Package Demo",
		.width = 500,
		.height = 300,
		.render = &render,
	});
}
