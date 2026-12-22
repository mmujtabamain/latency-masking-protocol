module test_dashboard;

import gpui;
import gpui::abi;
import gpui::protocol;

fn Element card_style(Element element)
{
	return element.bg(0x27272AFF).rounded(12).padding(16).border(1).border_color(0x3F3F46FF);
}

fn Element card(String title, String description)
{
	return gpui::div().style(&card_style).flex().flex_col().gap(8)
		.children(
			{
				gpui::text(title)
			.text_size(20)
			.text_color(0xFFFFFFFF), gpui::text(description).text_size(14).text_color(0xA1A1AAFF), });
}

fn Element render_dashboard()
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

fn void dashboard_arena_validates() @test
{
	defer protocol::dispose();

	abi::GpuiDotnetApiV3* api = abi::load_host_default();
	assert(api != null);

	protocol::begin();
	Element root = render_dashboard();
	assert(protocol::valid(root));

	abi::RenderArena arena;
	ulong revision;
	protocol::finalize(&arena, &revision);

	assert(arena.node_length == 10);
	assert(arena.child_length == 9);
	assert(arena.utf8_length == 81);
	assert(api.validate_render(&arena, root.id) == 0);
}
// An element built and never attached makes the host reject the whole frame (-13); the arena
// finds such elements so the window can say so instead of going blank.
fn void detached_elements_are_found() @test
{
	defer protocol::dispose();
	protocol::begin();
	Element root = render_dashboard();
	assert(protocol::detached(root.id) == 0);
	Element stray = gpui::div().child(gpui::text("built while hidden"));
	uint first;
	assert(protocol::detached(root.id, &first) == 1, "the stray parent; its text child is attached to it");
	assert(first == stray.id);
	root = root.child(stray);
	assert(protocol::detached(root.id) == 0);
}
