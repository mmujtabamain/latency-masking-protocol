module dashboard;

import gpui;

fn gpui::Element card_style(gpui::Element element)
{
	return element.bg(0x27272AFF).rounded(12).padding(16).border(1).border_color(0x3F3F46FF);
}

fn gpui::Element card(String title, String description)
{
	return gpui::div().style(&card_style).flex().flex_col().gap(8)
		.children(
			{
				gpui::text(title)
			.text_size(20)
			.text_color(0xFFFFFFFF), gpui::text(description).text_size(14).text_color(0xA1A1AAFF), });
}

fn gpui::Element render()
{
	return gpui::div().size_full().flex().gap(16).padding(24).bg(0x18181BFF)
		.children(
			{
				card("Projects", "12 active projects"),
				card("Deployments", "All systems operational"),
				card("Agents", "3 active agents"),
			}
		);
}

fn void main()
{
	gpui::run(
		{
			.title = "Dashboard",
			.width = 900,
			.height = 600,
			.render = &render,
		}
	);
}