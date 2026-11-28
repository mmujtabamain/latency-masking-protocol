module app;

import gpui;

fn gpui::Element render()
{
	return gpui::div().size_full().flex().items_center().justify_center().bg(0x18181BFF)
		.child(gpui::div().size(100, 100).rounded(12).bg(0x3B82F6FF));
}

fn void main()
{
	gpui::run(
		{
			.title = "My Application",
			.width = 800,
			.height = 600,
			.render = &render,
		}
	);
}
