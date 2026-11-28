module scrolldemo;

import gpui;

fn gpui::Element render()
{
	Element list = gpui::scroll("main")
		.size_full()
		.flex()
		.flex_col()
		.gap(8)
		.padding(24)
		.scrollbar_gutter(true);
	for (int i = 0; i < 50; i++)
	{
		list.child(gpui::textf("Item %d", i).text_size(18).text_color(0xFFFFFFFF));
	}
	return gpui::div().size_full().bg(0x18181BFF).child(list);
}

fn void main()
{
	gpui::run({
		.title = "Scroll",
		.width = 480,
		.height = 360,
		.render = &render,
	});
}
