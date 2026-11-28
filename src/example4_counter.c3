module counter;

import gpui;

int count = 0;

fn void increment()
{
	count++;
	gpui::notify();
}

fn gpui::Element render()
{
	return gpui::div().size_full().flex().flex_col().items_center().justify_center().gap(16).bg(0x18181BFF)
		.children(
			{
				gpui::textf("Count: %d", count)
			.text_size(32)
			.text_color(0xFFFFFFFF), gpui::div().padding(12).rounded(8).bg(0x3B82F6FF).text_color(0xFFFFFFFF)
				.on_click(&increment)
				.child(gpui::text("Increment")), });
}

fn void main()
{
	gpui::run(
		{
			.title = "Counter",
			.width = 640,
			.height = 480,
			.render = &render,
		}
	);
}