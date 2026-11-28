module listdemo;

import gpui;

fn gpui::Element item(uint index)
{
	return gpui::div().padding(12).border(1).border_color(0x3F3F46FF).bg(0x27272AFF)
		.child(gpui::textf("Virtual item %d", index).text_color(0xFFFFFFFF));
}

fn gpui::Element render()
{
	return gpui::div().size_full().padding(16).bg(0x18181BFF)
		.child(gpui::list("virtual-items", 10000, &item, 48, 48).size_full());
}

fn void main()
{
	gpui::run(
		{
			.title = "Virtual List",
			.width = 600,
			.height = 500,
			.render = &render,
		}
	);
}