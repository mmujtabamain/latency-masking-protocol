module server;

import gpui;
import gpui::runtime;
import lmp;
import netview;
import shared;
import std::core::mem;
import std::math;

// The server window: a header with live status, a World view (the map with interest cells,
// players, trails and grant arrows) and a Network view with two topologies (connections: the
// server star plus direct peer links; interests: groups and the directed grants in each), and a
// side panel with the selected player, live counters, controls and the LMP activity feed.
// Everything is drawn from copies: g_map (world) and g_net (overlay), published by the ENet thread.

enum View : char
{
	WORLD,
	NETWORK,
}

enum Topology : char
{
	CONNECTIONS,
	INTERESTS,
}

const int HEADER_HEIGHT = 52;
const int PANEL_WIDTH = 320;
const int TRAIL = 28;

const uint INK = 0xF4F4F5FF;
const uint MUTED = 0xA1A1AAFF;
const uint FAINT = 0x71717AFF;
const uint SURFACE = 0x18181BFF;
const uint SURFACE_2 = 0x232328FF;
const uint BACKGROUND = 0x0B0B0DFF;
const uint ACCENT = 0x60A5FAFF;
const uint PEER_LINK = 0x34D399FF;
const uint PENDING_LINK = 0xFBBF24FF;
const uint STAR_LINK = 0x3F3F46FF;
const uint WARN = 0xFCA5A5FF;

struct Trail
{
	int id;
	netview::Point[TRAIL] points;
	int head;
	int count;
}

View g_view = View.WORLD;
Topology g_topology = Topology.CONNECTIONS;
int g_selected;                 // player id, 0 for none
bool g_show_grants = true;
bool g_show_trails = true;
bool g_show_cells = true;
Trail[shared::MAX_CLIENTS] g_trails;
netview::Snapshot g_view_net;   // the GUI thread's copy of g_net
DelayField g_live_delay = { .draft[0] = '0', .length = 1 };
DelayField g_live_loss = { .draft[0] = '0', .length = 1 };
bool g_live_invalid;

// ---- Events -----------------------------------------------------------------------------------

fn void show_world() { g_view = View.WORLD; (void)gpui::notify(); }
fn void show_network() { g_view = View.NETWORK; (void)gpui::notify(); }
fn void show_connections() { g_topology = Topology.CONNECTIONS; (void)gpui::notify(); }
fn void show_interests() { g_topology = Topology.INTERESTS; (void)gpui::notify(); }
fn void toggle_grants() { g_show_grants = !g_show_grants; (void)gpui::notify(); }
fn void toggle_trails() { g_show_trails = !g_show_trails; (void)gpui::notify(); }
fn void toggle_cells() { g_show_cells = !g_show_cells; (void)gpui::notify(); }
fn void clear_selection() { g_selected = 0; (void)gpui::notify(); }
fn void clear_feed() { mem::@atomic_store(g_clear_feed, true); }

fn void toggle_relay()
{
	mem::@atomic_store(g_relay_enabled, !mem::@atomic_load(g_relay_enabled));
	(void)gpui::notify();
}

fn void select_player(ulong id)
{
	g_selected = g_selected == (int)id ? 0 : (int)id;
	(void)gpui::notify();
}

fn void live_delay_changed(String value) { g_live_delay.edit(value); }
fn void live_loss_changed(String value) { g_live_loss.edit(value); }

fn void apply_live_impairment_clicked()
{
	int delay = g_live_delay.milliseconds();
	int loss = g_live_loss.milliseconds();
	g_live_invalid = delay < 0 || loss < 0 || loss > 100;
	if (!g_live_invalid)
	{
		mem::@atomic_store(g_live_delay_ms, delay);
		mem::@atomic_store(g_live_loss_percent, loss);
		mem::@atomic_store(g_live_impair_version, mem::@atomic_load(g_live_impair_version) + 1);
	}
	(void)gpui::notify();
}

fn void submit_live_delay(String value) { live_delay_changed(value); apply_live_impairment_clicked(); }
fn void submit_live_loss(String value) { live_loss_changed(value); apply_live_impairment_clicked(); }

// ---- Small parts ------------------------------------------------------------------------------

fn gpui::Element toggle(String text, bool on, ClickCallback on_click)
{
	return gpui::checkbox(text, on).text_size(12).text_color(0xD4D4D8FF)
		.hover_bg(0x27272AFF).hover_text_color(0xFAFAFAFF)
		.active_bg(0x3F3F46FF).active_text_color(0xFFFFFFFF)
		.on_click(on_click);
}

fn gpui::Element small_button(String text, ClickCallback on_click, bool primary = false)
{
	return gpui::button(text).flex_none().padding_x(10).height(26).rounded(6).text_size(12)
		.bg(primary ? 0xE4E4E7FF : SURFACE_2).text_color(primary ? 0x18181BFF : MUTED)
		.hover_bg(primary ? 0xF4F4F5FF : 0x2E2E35FF).on_click(on_click);
}

fn gpui::Element label(String text, uint color = MUTED, float size = 12)
{
	return gpui::text(text).text_size(size).text_color(color);
}

fn gpui::Element chip(String text, uint color = MUTED)
{
	return gpui::div().flex_none().padding_x(8).height(22).rounded(11).bg(SURFACE_2).flex().items_center()
		.child(label(text, color, 11));
}

fn gpui::Element tab(String text, bool active, ClickCallback on_click)
{
	return gpui::button(text).flex_none().padding_x(14).height(30).rounded(6).text_size(13)
		.bg(active ? ACCENT : SURFACE_2).text_color(active ? 0x0B0B0DFF : 0xD4D4D8FF)
		.hover_bg(active ? ACCENT : 0x2E2E35FF).on_click(on_click);
}

fn gpui::Element section(String title)
{
	return gpui::div().flex().flex_col().gap(6).padding(12).rounded(8).bg(SURFACE)
		.child(label(title, INK, 13).text_weight(600));
}

fn gpui::Element row(String name, String value, uint color = INK)
{
	return gpui::div().flex().justify_between().gap(8)
		.child(label(name, MUTED, 12))
		.child(label(value, color, 12));
}

fn gpui::Element swatch(uint color, String text)
{
	return gpui::div().flex().items_center().gap(5)
		.child(gpui::div().size(10, 10).rounded(5).bg(color))
		.child(label(text, MUTED, 11));
}

fn String ms_text(long us) => us > 0 ? string::tformat("%.1f ms", (double)us / 1000.0) : "unknown";

// ---- Dotted geometry --------------------------------------------------------------------------

fn gpui::Element add_dots(gpui::Element parent, netview::Point a, netview::Point b, float spacing, float dot,
	uint color, float trim_a = 0, float trim_b = 0)
{
	netview::Point[256] points;
	int n = netview::dots(a, b, spacing, trim_a, trim_b, points[..]);
	for (int i = 0; i < n; i++)
	{
		parent = parent.child(gpui::div().absolute().left(points[i].x - dot / 2).top(points[i].y - dot / 2)
			.size(dot, dot).rounded(dot / 2).bg(color));
	}
	return parent;
}

fn gpui::Element add_arrow(gpui::Element parent, netview::Point a, netview::Point b, uint color, float trim,
	float offset = 0, float dot = 3)
{
	if (offset != 0) netview::offset_pair(&a, &b, offset);
	parent = add_dots(parent, a, b, 6, dot, color, trim, trim + 4);
	netview::Point[5] head;
	int n = netview::arrow_head(a, b, trim, 9, head[..]);
	for (int i = 0; i < n; i++)
	{
		float size = i == 0 ? dot + 2 : dot + 1;
		parent = parent.child(gpui::div().absolute().left(head[i].x - size / 2).top(head[i].y - size / 2)
			.size(size, size).rounded(size / 2).bg(color));
	}
	return parent;
}

fn gpui::Element node_disc(netview::Node* n, netview::Point at, float radius, bool selected, String caption)
{
	gpui::Element disc = gpui::div().absolute().left(at.x - radius).top(at.y - radius).size(radius * 2, radius * 2)
		.rounded(radius).bg(n.color).center()
		.child(gpui::textf("P%d", n.player).text_size(11).text_color(0x111113FF).text_weight(600))
		.on_click_payload(&select_player, (ulong)n.player);
	if (selected)
	{
		disc = disc.border(3).border_color(0xFFFFFFFF);
	}
	else if (!(n.mode & lmp::MODE_PEERS))
	{
		disc = disc.border(2).border_color(0x52525BFF);
	}
	return gpui::div().absolute().left(0).top(0).size_full()
		.child(disc)
		.child(gpui::div().absolute().left(at.x - 60).top(at.y + radius + 2).width(120).flex().justify_center()
			.child(label(caption, MUTED, 10)));
}

// ---- World view -------------------------------------------------------------------------------

fn void remember_trails(WorldState* state)
{
	foreach (&box : state.boxes[:state.count])
	{
		Trail* t;
		foreach (&candidate : g_trails) if (candidate.id == box.id) t = candidate;
		if (!t)
		{
			foreach (&candidate : g_trails)
			{
				bool live;
				foreach (&other : state.boxes[:state.count]) if (other.id == candidate.id) live = true;
				if (!candidate.id || !live)
				{
					*candidate = { .id = box.id };
					t = candidate;
					break;
				}
			}
		}
		if (!t) continue;
		netview::Point last = t.points[(t.head - 1 + TRAIL) % TRAIL];
		if (t.count && math::abs(last.x - box.x) + math::abs(last.y - box.y) < 6) continue;
		t.points[t.head] = { box.x, box.y };
		t.head = (t.head + 1) % TRAIL;
		if (t.count < TRAIL) t.count++;
	}
}

fn gpui::Element render_world_view(WorldState* state, netview::Snapshot* net, float size)
{
	float scale = size / shared::WORLD_WIDTH;
	gpui::Element map = gpui::div().relative().size(size, size).flex_none().overflow_hidden().rounded(6);
	if (size <= 0) return map;
	map = map.child(shared::grid(size, size, 0, 0, shared::GRID_STEP * scale));

	netview::Node* selected = g_selected ? &net.nodes[math::max(0, net.node_of_player(g_selected))] : null;
	if (selected && selected.player != g_selected) selected = null;
	if (g_show_cells)
	{
		float tile = shared::CELL_SIZE * scale;
		int[9] around;
		int around_count = selected && selected.cell >= 0 ? shared::neighbourhood(selected.cell, around[..]) : 0;
		for (int cell = 0; cell < shared::CELLS; cell++)
		{
			float x = (float)(cell % shared::CELLS_PER_SIDE) * tile;
			float y = (float)(cell / shared::CELLS_PER_SIDE) * tile;
			int publishers;
			for (int i = 0; i < net.node_count; i++) if (net.nodes[i].cell == cell) publishers++;
			bool interest;
			for (int k = 0; k < around_count; k++) if (around[k] == cell) interest = true;
			uint fill = selected && selected.cell == cell ? 0x60A5FA40 : interest ? 0x60A5FA1C : publishers ? 0xFFFFFF08 : 0;
			gpui::Element tile_box = gpui::div().absolute().left(x).top(y).size(tile, tile)
				.border(1).border_color(0x3F3F4699);
			if (fill) tile_box = tile_box.bg(fill);
			tile_box = tile_box.child(gpui::div().absolute().left(5).top(4)
				.child(label(string::tformat("cell %d", cell), 0x52525BFF, 10)));
			map = map.child(tile_box);
		}
	}
	if (g_show_trails)
	{
		foreach (&t : g_trails)
		{
			if (!t.id || t.count < 2) continue;
			uint color = shared::box_color(t.id) & 0xFFFFFF00;
			for (int k = 0; k < t.count; k++)
			{
				netview::Point p = t.points[(t.head - 1 - k + TRAIL * 2) % TRAIL];
				float alpha = 160.0f * (1.0f - (float)k / TRAIL);
				map = map.child(gpui::div().absolute().left(p.x * scale - 2).top(p.y * scale - 2).size(4, 4).rounded(2)
					.bg(color | (uint)alpha));
			}
		}
	}
	if (g_show_grants)
	{
		for (int i = 0; i < net.grant_count; i++)
		{
			netview::Grant* g = &net.grants[i];
			netview::Node* from = &net.nodes[g.from];
			netview::Node* to = &net.nodes[g.to];
			bool focus = !g_selected || from.player == g_selected || to.player == g_selected;
			uint color = netview::group_color(g.group);
			if (!focus) color = (color & 0xFFFFFF00) | 0x40;
			map = add_arrow(map, { from.x * scale, from.y * scale }, { to.x * scale, to.y * scale }, color,
				shared::BOX_SIZE * scale * 0.75f, 4);
		}
	}
	foreach (&box : state.boxes[:state.count])
	{
		gpui::Element square = shared::player_square(box, box.x * scale, box.y * scale, shared::BOX_SIZE * scale, box.id == g_selected)
			.on_click_payload(&select_player, (ulong)box.id);
		map = map.child(square);
	}
	return map;
}

// ---- Network view -----------------------------------------------------------------------------

fn gpui::Element render_connections(netview::Snapshot* net, float size)
{
	gpui::Element canvas = gpui::div().relative().size(size, size).flex_none().overflow_hidden().rounded(6).bg(0x101012FF);
	if (size <= 0) return canvas;
	netview::Point centre = { size / 2, size / 2 };
	float radius = math::max(12.0f, math::min(22.0f, size / 30));
	float ring_radius = size * 0.38f;
	netview::Point[netview::MAX_NODES] at;
	for (int i = 0; i < net.node_count; i++) at[i] = netview::ring(net.node_count, i, centre.x, centre.y, ring_radius);

	// The server star: every client's upstream connection, labelled with the RTT it reports.
	for (int i = 0; i < net.node_count; i++)
	{
		canvas = add_dots(canvas, centre, at[i], 9, 2, STAR_LINK, 34, radius + 3);
		netview::Point mid = { centre.x + (at[i].x - centre.x) * 0.62f, centre.y + (at[i].y - centre.y) * 0.62f };
		canvas = canvas.child(gpui::div().absolute().left(mid.x - 26).top(mid.y - 7).width(52).flex().justify_center()
			.child(label(net.nodes[i].rtt_us > 0 ? string::tformat("%d ms", (int)(net.nodes[i].rtt_us / 1000)) : "", FAINT, 9)));
	}
	// Direct peer links: one physical connection; an arrow per direction that holds a grant.
	for (int i = 0; i < net.link_count; i++)
	{
		netview::Link* l = &net.links[i];
		bool focus = !g_selected || net.nodes[l.a].player == g_selected || net.nodes[l.b].player == g_selected;
		if (l.pending)
		{
			canvas = add_dots(canvas, at[l.a], at[l.b], 12, 3, focus ? PENDING_LINK : 0xFBBF2440, radius + 4, radius + 4);
			continue;
		}
		uint color = focus ? PEER_LINK : 0x34D39940;
		if (l.a_to_b) canvas = add_arrow(canvas, at[l.a], at[l.b], color, radius + 3, l.b_to_a ? 4 : 0);
		if (l.b_to_a) canvas = add_arrow(canvas, at[l.b], at[l.a], color, radius + 3, l.a_to_b ? 4 : 0);
	}
	canvas = canvas.child(gpui::div().absolute().left(centre.x - 32).top(centre.y - 22).size(64, 44).rounded(8)
		.bg(0x27272AFF).border(1).border_color(0x52525BFF).center().flex_col()
		.child(label("Server", INK, 12).text_weight(600))
		.child(label(string::tformat("%d clients", net.node_count), FAINT, 9)));
	for (int i = 0; i < net.node_count; i++)
	{
		netview::Node* n = &net.nodes[i];
		String caption = string::tformat("%s · %d↑ %d↓", netview::mode_name(n.mode), n.grants_out, n.grants_in);
		canvas = canvas.child(node_disc(n, at[i], radius, n.player == g_selected, caption));
	}
	if (!net.node_count)
	{
		canvas = canvas.child(gpui::div().absolute().left(0).top(centre.y + 30).width(size).flex().justify_center()
			.child(label("No clients connected. Start one with ./run.sh client.", FAINT, 12)));
	}
	return canvas;
}

fn gpui::Element render_interests(netview::Snapshot* net, float size)
{
	gpui::Element canvas = gpui::div().relative().size(size, size).flex_none().overflow_hidden().rounded(6).bg(0x101012FF);
	if (size <= 0) return canvas;
	float radius = math::max(11.0f, math::min(18.0f, size / 36));
	bool spatial = netview::is_spatial(net);
	netview::Node* selected = g_selected && net.node_of_player(g_selected) >= 0 ? &net.nodes[net.node_of_player(g_selected)] : null;
	netview::Point[netview::MAX_NODES] at;
	for (int i = 0; i < net.node_count; i++) at[i] = netview::interest_position(net, i, size);

	if (spatial)
	{
		// One tile per cell group: its publishers and subscribers; the selected player's
		// subscriptions are outlined.
		float tile = size / shared::CELLS_PER_SIDE;
		for (int cell = 0; cell < shared::CELLS; cell++)
		{
			ulong id = shared::CELL_GROUP_BASE + (ulong)cell;
			int g = net.group_index(id, false);
			bool subscribed;
			if (selected) for (int k = 0; k < selected.subscription_count; k++) if (selected.subscriptions[k] == id) subscribed = true;
			uint color = netview::group_color(id);
			gpui::Element tile_box = gpui::div().absolute().left((float)(cell % shared::CELLS_PER_SIDE) * tile + 2)
				.top((float)(cell / shared::CELLS_PER_SIDE) * tile + 2).size(tile - 4, tile - 4).rounded(6)
				.bg(g >= 0 && net.groups[g].publishers ? (color & 0xFFFFFF00) | 0x14 : 0x16161AFF)
				.border(subscribed ? 2 : 1).border_color(subscribed ? 0xFFFFFFCC : (color & 0xFFFFFF00) | 0x55)
				.child(gpui::div().absolute().left(6).top(4).flex().flex_col()
					.child(label(string::tformat("cell %d", cell), (color & 0xFFFFFF00) | 0xCC, 10))
					.child(label(g >= 0 ? string::tformat("%d pub · %d sub", net.groups[g].publishers, net.groups[g].subscribers) : "empty",
						FAINT, 9)));
			canvas = canvas.child(tile_box);
		}
	}
	else
	{
		// One movement group for everyone: a hub, with a spoke for each member.
		netview::Point hub = { size / 2, size / 2 };
		for (int i = 0; i < net.node_count; i++) canvas = add_dots(canvas, hub, at[i], 10, 2, 0x60A5FA55, 40, radius + 3);
		canvas = canvas.child(gpui::div().absolute().left(hub.x - 46).top(hub.y - 30).size(92, 60).rounded(30)
			.bg(0x1E3A5FFF).border(1).border_color(ACCENT).center().flex_col()
			.child(label("global", INK, 12).text_weight(600))
			.child(label(net.group_index(shared::GLOBAL_GROUP, false) >= 0
				? string::tformat("%d pub · %d sub", net.groups[net.group_index(shared::GLOBAL_GROUP, false)].publishers,
					net.groups[net.group_index(shared::GLOBAL_GROUP, false)].subscribers)
				: "no members", MUTED, 9)));
	}
	for (int i = 0; i < net.grant_count; i++)
	{
		netview::Grant* g = &net.grants[i];
		bool focus = !g_selected || net.nodes[g.from].player == g_selected || net.nodes[g.to].player == g_selected;
		uint color = netview::group_color(g.group);
		if (!focus) color = (color & 0xFFFFFF00) | 0x40;
		canvas = add_arrow(canvas, at[g.from], at[g.to], color, radius + 3, 4);
	}
	for (int i = 0; i < net.node_count; i++)
	{
		netview::Node* n = &net.nodes[i];
		String caption = string::tformat("%d sub · %d↑ %d↓", n.subscription_count, n.grants_out, n.grants_in);
		canvas = canvas.child(node_disc(n, at[i], radius, n.player == g_selected, caption));
	}
	return canvas;
}

fn gpui::Element render_legend(netview::Snapshot* net)
{
	gpui::Element legend = gpui::div().flex().flex_wrap(1).gap_x(14).gap_y(4).items_center();
	if (g_view == View.WORLD)
	{
		legend = legend.child(swatch(0x60A5FA66, "selected player's 3×3 interest cells"))
			.child(swatch(PEER_LINK, "grant: publisher → recipient, coloured by group"))
			.child(label("Click a player to inspect it.", FAINT, 11));
	}
	else if (g_topology == Topology.CONNECTIONS)
	{
		legend = legend.child(swatch(STAR_LINK, "upstream to the server (client-reported RTT)"))
			.child(swatch(PEER_LINK, "direct peer link, arrow per granted direction"))
			.child(swatch(PENDING_LINK, "introduced, no grant yet"))
			.child(label("n↑ m↓: grants out and in", FAINT, 11));
	}
	else
	{
		legend = legend.child(swatch(0x60A5FAFF, "global group"))
			.child(swatch(0x34D399FF, "cell groups (one colour each)"))
			.child(label("Arrows are directed grants inside a group; a selected player's subscriptions are outlined.", FAINT, 11));
	}
	return legend;
}

// ---- Side panel -------------------------------------------------------------------------------

fn gpui::Element render_inspector(netview::Snapshot* net)
{
	gpui::Element box = section("Player");
	int index = g_selected ? net.node_of_player(g_selected) : -1;
	if (index < 0)
	{
		return box.child(label("Click a player in either view to see its session, interests and routes.", FAINT, 12));
	}
	netview::Node* n = &net.nodes[index];
	box = box.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::div().size(14, 14).rounded(4).bg(n.color))
			.child(label(string::tformat("P%d", n.player), INK, 14).text_weight(600))
			.child(gpui::div().flex_1())
			.child(small_button("Clear", &clear_selection)))
		.child(row("Mode", netview::mode_name(n.mode)))
		.child(row("Server RTT", ms_text(n.rtt_us)))
		.child(row("Position", string::tformat("%.0f, %.0f", n.x, n.y)))
		.child(row("Publishes in", n.publication ? netview::group_name(n.publication) : "nothing"))
		.child(row("Subscriptions", string::tformat("%d", n.subscription_count)))
		.child(row("Peer port", n.peer_port ? string::tformat("%d", n.peer_port) : "none"));
	int shown;
	for (int i = 0; i < net.grant_count && shown < 8; i++)
	{
		netview::Grant* g = &net.grants[i];
		if (g.from != index && g.to != index) continue;
		shown++;
		bool out = g.from == index;
		box = box.child(gpui::div().flex().items_center().gap(6)
			.child(gpui::div().size(8, 8).rounded(4).bg(netview::group_color(g.group)))
			.child(label(out ? string::tformat("previews to P%d", net.nodes[g.to].player)
				: string::tformat("previews from P%d", net.nodes[g.from].player), INK, 12))
			.child(gpui::div().flex_1())
			.child(label(netview::group_name(g.group), FAINT, 11)));
	}
	if (!shown) box = box.child(label("No direct routes: its updates go through the server.", FAINT, 12));
	return box;
}

fn gpui::Element render_counters(netview::Snapshot* net)
{
	lmp::ServerMetrics* m = &net.metrics;
	return section("LMP activity")
		.child(row("Movement inputs", string::tformat("%.0f/s  (%d)", net.rates.inputs, net.inputs)))
		.child(row("List submissions", string::tformat("%.0f/s  (%d)", net.rates.submissions, m.submissions)))
		.child(row("Relayed previews", string::tformat("%.0f/s  (%d)", net.rates.relayed, m.relayed)))
		.child(row("Active grants", string::tformat("%d", net.grant_count)))
		.child(row("Grants issued", string::tformat("%d  (%.1f/s)", m.grants, net.rates.grants)))
		.child(row("Revocations", string::tformat("%d", m.revocations)))
		.child(row("Transfers", string::tformat("%d", m.transfers)))
		.child(row("Rejected / invalid", string::tformat("%d / %d", m.rejected, m.invalid), m.rejected || m.invalid ? WARN : INK));
}

fn gpui::Element render_controls_panel()
{
	int applied = mem::@atomic_load(g_processing_delay_ms);
	bool relay = mem::@atomic_load(g_relay_enabled);
	gpui::Element box = section("Controls")
		.child(label("Processing delay (ms before each input is simulated)", MUTED, 12))
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::input("processing-delay").width(72).height(30).text_size(13).value(g_processing_delay.value())
				.on_change(&processing_delay_changed).on_submit(&submit_processing_delay))
			.child(small_button("Apply", &apply_processing_delay, true)))
		.child(label(g_processing_delay.invalid ? string::tformat("Enter 0 to %d ms.", shared::MAX_DELAY_MS)
			: string::tformat("Active: %d ms", applied), g_processing_delay.invalid ? WARN : FAINT, 11))
		.child(label("Server send delay (ms) and loss (%)", MUTED, 12))
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::input("live-delay").width(64).height(30).text_size(13).value(g_live_delay.value())
				.on_change(&live_delay_changed).on_submit(&submit_live_delay))
			.child(gpui::input("live-loss").width(56).height(30).text_size(13).value(g_live_loss.value())
				.on_change(&live_loss_changed).on_submit(&submit_live_loss))
			.child(small_button("Set", &apply_live_impairment_clicked, true)))
		.child(label(g_live_invalid ? "Delay 0 or more, loss 0 to 100." :
			string::tformat("Active: %d ms, %d%% loss on every datagram the server sends (slows the server path, not peer links)",
				mem::@atomic_load(g_live_delay_ms), mem::@atomic_load(g_live_loss_percent)), g_live_invalid ? WARN : FAINT, 11))
		.child(toggle("Relay inputs to relay-mode clients", relay, &toggle_relay));
	if (g_view == View.WORLD)
	{
		box = box.child(toggle("Show interest cells", g_show_cells, &toggle_cells))
			.child(toggle("Show grant arrows", g_show_grants, &toggle_grants))
			.child(toggle("Show movement trails", g_show_trails, &toggle_trails));
	}
	return box;
}

fn gpui::Element render_feed(netview::Snapshot* net)
{
	gpui::Element box = section("Activity")
		.child(gpui::div().flex().items_center()
			.child(label("Grants, transfers, introductions, joins", FAINT, 11).flex_1())
			.child(small_button("Clear", &clear_feed)));
	if (!net.feed_count) return box.child(label("Nothing yet.", FAINT, 12));
	for (int age = 0; age < net.feed_count && age < 16; age++)
	{
		netview::Activity* e = net.recent(age);
		double seconds = (double)(net.at - e.at) / 1_000_000.0;
		uint color = INK;
		switch (e.kind)
		{
			case GRANT: color = PEER_LINK;
			case TRANSFER: color = ACCENT;
			case END: color = 0xFDBA74FF;
			case INTRODUCE: color = PENDING_LINK;
			default: color = MUTED;
		}
		box = box.child(gpui::div().flex().gap(8)
			.child(label(string::tformat("%4.1fs", seconds), FAINT, 11).width(40).flex_none())
			.child(label(e.describe(), color, 11)));
	}
	return box;
}

// ---- Window -----------------------------------------------------------------------------------

fn gpui::Element render_header(WorldState* state, netview::Snapshot* net, netview::Layout* layout)
{
	int links;
	int pending;
	for (int i = 0; i < net.link_count; i++)
	{
		if (net.links[i].pending)
		{
			pending++;
		}
		else
		{
			links++;
		}
	}
	bool spatial = netview::is_spatial(net) || g_spatial;
	gpui::Element chips = gpui::div().flex().flex_wrap(1).gap(6).items_center()
		.child(chip(string::tformat("%d players", state.count), INK))
		.child(chip(string::tformat("%d peer links", links), links ? PEER_LINK : MUTED))
		.child(chip(string::tformat("%d introductions", pending), pending ? PENDING_LINK : MUTED))
		.child(chip(string::tformat("%d grants", net.grant_count), net.grant_count ? INK : MUTED))
		.child(chip(spatial ? "spatial interests" : "global interest", spatial ? ACCENT : MUTED));
	gpui::Element title = gpui::div().flex().items_center().gap(10).min_width(0)
		.child(label("LMP Server", INK, 15).text_weight(700).flex_none());
	if (!layout.narrow) title = title.child(label(string::tformat("%s:%d", g_bind, g_port), FAINT, 12).flex_none());
	gpui::Element tabs = gpui::div().flex().gap(6).flex_none()
		.child(tab("World", g_view == View.WORLD, &show_world))
		.child(tab("Network", g_view == View.NETWORK, &show_network));
	gpui::Element header = gpui::div().width_full().height(layout.header).flex_none().bg(SURFACE).padding_x(16).overflow_hidden();
	if (layout.one_row_header)
	{
		return header.flex().items_center().gap(12).child(title).child(chips).child(gpui::div().flex_1()).child(tabs);
	}
	return header.flex().flex_col().justify_center().gap(8)
		.child(gpui::div().flex().items_center().justify_between().gap(8).child(title).child(tabs))
		.child(chips);
}

fn gpui::Element render()
{
	WorldState state;
	netview::Snapshot* net = &g_view_net;
	g_map_mutex.lock()!!;
	state = g_map;
	*net = g_net;
	g_map_mutex.unlock();
	remember_trails(&state);
	if (g_selected && net.node_of_player(g_selected) < 0)
	{
		bool present;
		foreach (&box : state.boxes[:state.count]) if (box.id == g_selected) present = true;
		if (!present) g_selected = 0;
	}

	float width = VIEW_WIDTH;
	float height = VIEW_HEIGHT;
	gpui::viewport_size(&width, &height);
	netview::Layout layout = netview::layout_for(width, height, g_view == View.NETWORK, HEADER_HEIGHT, PANEL_WIDTH);
	float size = layout.canvas;

	gpui::Element canvas;
	if (g_view == View.WORLD)
	{
		canvas = render_world_view(&state, net, size);
	}
	else
	{
		canvas = g_topology == Topology.CONNECTIONS ? render_connections(net, size) : render_interests(net, size);
	}
	gpui::Element main = gpui::div().flex().flex_col().items_center().gap(8).padding(12);
	if (!layout.narrow) main = main.flex_1().overflow_hidden();
	if (g_view == View.NETWORK)
	{
		gpui::Element bar = gpui::div().flex().flex_col().gap(6).items_center().width(size)
			.child(gpui::div().flex().gap(8)
				.child(tab("Connections", g_topology == Topology.CONNECTIONS, &show_connections))
				.child(tab("Interests", g_topology == Topology.INTERESTS, &show_interests)))
			.child(label(g_topology == Topology.CONNECTIONS
				? "Default topology: the server star with the direct peer links on top"
				: "Interest topology: who publishes where and the directed grants per group", FAINT, 12));
		main = main.child(bar);
	}
	main = main.child(canvas).child(gpui::div().width(size).child(render_legend(net)));

	gpui::Element panel = gpui::div().flex().flex_col().gap(10).padding(12)
		.child(render_inspector(net))
		.child(render_counters(net))
		.child(render_controls_panel())
		.child(render_feed(net));
	gpui::Element body;
	if (layout.narrow)
	{
		// One column: canvas, then the panel, scrolling together.
		body = gpui::scroll("server-body").width_full().flex_1().scroll_y()
			.child(gpui::div().width_full().flex().flex_col().child(main).child(panel));
	}
	else
	{
		body = gpui::div().width_full().flex_1().flex().overflow_hidden().child(main)
			.child(gpui::scroll("server-panel").width(PANEL_WIDTH).flex_none().height_full().scroll_y().child(panel));
	}
	return gpui::div().size_full().flex().flex_col().overflow_hidden().bg(BACKGROUND)
		.child(render_header(&state, net, &layout))
		.child(body);
}
