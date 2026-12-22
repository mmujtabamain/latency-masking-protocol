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
const int PANEL_WIDTH = 280;
const int TRAIL = 16;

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
bool g_show_panel = true;        // the side panel (details, controls, feed)
bool g_show_controls;           // the controls section is folded by default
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
fn void toggle_panel() { g_show_panel = !g_show_panel; (void)gpui::notify(); }
fn void toggle_controls() { g_show_controls = !g_show_controls; (void)gpui::notify(); }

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

// ---- Lines ------------------------------------------------------------------------------------
// Solid lines are native paths in one drawing layer per canvas (`ink`), added under the nodes.

fn gpui::Element new_ink(float size)
{
	return gpui::drawing().absolute().left(0).top(0).size(size, size);
}

fn void add_line(gpui::Element* ink, netview::Point a, netview::Point b, uint color, float width,
	float trim_a = 0, float trim_b = 0)
{
	netview::Point from;
	netview::Point to;
	if (!netview::trim(a, b, trim_a, trim_b, &from, &to)) return;
	*ink = ink.child(gpui::path().stroke(color, width).move_to(from.x, from.y).line_to(to.x, to.y));
}

const float BAR_SPACING = 6;
const float BAR_WIDTH = 2.5f;
const float BAR_HEIGHT = 7;
const float CHEVRON_SPACING = 9;
const float CHEVRON_SIZE = 5f;
const float CHEVRON_THICKNESS = 3;

// Draw each physical link once. Anchor both styles at the lower player ID.
fn void add_flow(gpui::Element* ink, netview::Point a, netview::Point b, uint color, float trim,
	bool bright, bool reverse, bool both)
{
	if (reverse)
	{
		netview::Point tmp = a;
		a = b;
		b = tmp;
	}
	netview::Point[3 * 160] points;
	float dx = b.x - a.x;
	float dy = b.y - a.y;
	float length = math::sqrt(dx * dx + dy * dy);
	if (length <= 2 * trim) return;
	int n = both ? (int)((length - 2 * trim) / BAR_SPACING) + 1
		: netview::chevrons(a, b, trim, trim, CHEVRON_SPACING, CHEVRON_SIZE, points[..], reverse);
	if (!n) return;
	float fx = dx / length * CHEVRON_THICKNESS;
	float fy = dy / length * CHEVRON_THICKNESS;
	gpui::Element row = gpui::path().fill((color & 0xFFFFFF00) | (bright ? (both ? 0xFF : 0xE0) : 0x48));
	for (int k = 0; k < n; k++)
	{
		if (both)
		{
			float d = trim + (float)k * BAR_SPACING;
			float width = netview::bar_width(length - trim - d, BAR_WIDTH);
			if (width <= 0) break;
			float ux = dx / length;
			float uy = dy / length;
			float x = a.x + ux * d;
			float y = a.y + uy * d;
			float nx = -uy * BAR_HEIGHT * 0.5f;
			float ny = ux * BAR_HEIGHT * 0.5f;
			row = row.move_to(x + nx, y + ny)
				.line_to(x + nx + ux * width, y + ny + uy * width)
				.line_to(x - nx + ux * width, y - ny + uy * width)
				.line_to(x - nx, y - ny).close_path();
			continue;
		}
		netview::Point arm = points[k * 3];
		netview::Point tip = points[k * 3 + 1];
		netview::Point other = points[k * 3 + 2];
		if ((float)k * CHEVRON_SPACING + CHEVRON_SIZE + CHEVRON_THICKNESS > length - 2 * trim)
		{
			netview::Point axis = { dx / length, dy / length };
			netview::Point end = { b.x - axis.x * trim, b.y - axis.y * trim };
			netview::Point[4] band = { arm, { arm.x + fx, arm.y + fy }, { tip.x + fx, tip.y + fy }, tip };
			for (int side = 0; side < 2; side++)
			{
				netview::Point[5] clipped;
				int count = netview::clip_arm(band, end, axis, &clipped);
				if (count >= 3)
				{
					row = row.move_to(clipped[0].x, clipped[0].y);
					for (int j = 1; j < count; j++) row = row.line_to(clipped[j].x, clipped[j].y);
					row = row.close_path();
				}
				band = { tip, { tip.x + fx, tip.y + fy }, { other.x + fx, other.y + fy }, other };
			}
			continue;
		}
		row = row.move_to(arm.x, arm.y)
			.line_to(arm.x + fx, arm.y + fy)
			.line_to(tip.x + fx, tip.y + fy)
			.line_to(other.x + fx, other.y + fy)
			.line_to(other.x, other.y)
			.line_to(tip.x, tip.y)
			.close_path();
	}
	*ink = ink.child(row);
}

fn gpui::Element node_disc(netview::Node* n, netview::Point at, float radius, bool selected)
{
	gpui::Element disc = gpui::div().absolute().left(at.x - radius).top(at.y - radius).size(radius * 2, radius * 2)
		.rounded(radius).bg(n.color).center()
		.child(gpui::textf("%d", n.player).text_size(11).text_color(0x111113FF).text_weight(600))
		.on_click_payload(&select_player, (ulong)n.player);
	if (selected)
	{
		disc = disc.border(3).border_color(0xFFFFFFFF);
	}
	else if (!(n.mode & lmp::MODE_PEERS))
	{
		// Not taking part in peer discovery (server-only or relay): a grey ring sets it apart.
		disc = disc.border(2).border_color(0x71717AFF);
	}
	return disc;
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
			bool interest;
			for (int k = 0; k < around_count; k++) if (around[k] == cell) interest = true;
			uint fill = selected && selected.cell == cell ? 0x60A5FA38 : interest ? 0x60A5FA18 : 0;
			gpui::Element tile_box = gpui::div().absolute().left(x).top(y).size(tile, tile)
				.border(1).border_color(0x3F3F4680);
			if (fill) tile_box = tile_box.bg(fill);
			map = map.child(tile_box);
		}
	}
	gpui::Element ink = new_ink(size);
	map = map.child(ink);
	if (g_show_trails)
	{
		foreach (&t : g_trails)
		{
			if (!t.id || t.count < 2) continue;
			uint color = (shared::box_color(t.id) & 0xFFFFFF00) | 0x55;
			netview::Point first = t.points[(t.head - 1 + TRAIL) % TRAIL];
			gpui::Element trail = gpui::path().stroke(color, 2).move_to(first.x * scale, first.y * scale);
			for (int k = 1; k < t.count; k++)
			{
				netview::Point p = t.points[(t.head - 1 - k + TRAIL * 2) % TRAIL];
				trail = trail.line_to(p.x * scale, p.y * scale);
			}
			ink = ink.child(trail);
		}
	}
	if (g_show_grants)
	{
		for (int i = 0; i < net.link_count; i++)
		{
			netview::Link* l = &net.links[i];
			if (l.pending) continue;
			netview::Grant* g = &net.grants[l.route_grant];
			netview::Point from;
			netview::Point to;
			if (!net.world_route(g, state, &from, &to)) continue;
			bool focus = !g_selected || net.nodes[g.from].player == g_selected || net.nodes[g.to].player == g_selected;
			add_flow(&ink, { from.x * scale, from.y * scale }, { to.x * scale, to.y * scale }, netview::group_color(g.group),
				shared::BOX_SIZE * scale * 0.75f, focus, net.nodes[g.from].player > net.nodes[g.to].player, l.a_to_b && l.b_to_a);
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
	gpui::Element ink = new_ink(size);
	canvas = canvas.child(ink);

	// The server star: every client's upstream connection (its RTT is in the player panel).
	for (int i = 0; i < net.node_count; i++) add_line(&ink, centre, at[i], STAR_LINK, 1, 24, radius + 2);
	// Direct peer links: one row per connection, with bars for reciprocal grants.
	for (int i = 0; i < net.link_count; i++)
	{
		netview::Link* l = &net.links[i];
		bool focus = !g_selected || net.nodes[l.a].player == g_selected || net.nodes[l.b].player == g_selected;
		if (l.pending)
		{
			add_line(&ink, at[l.a], at[l.b], focus ? 0xFBBF24B0 : 0xFBBF2440, 1.5f, radius + 3, radius + 3);
			continue;
		}
		netview::Grant* g = &net.grants[l.route_grant];
		add_flow(&ink, at[g.from], at[g.to], PEER_LINK, radius + 3, focus,
			net.nodes[g.from].player > net.nodes[g.to].player, l.a_to_b && l.b_to_a);
	}
	canvas = canvas.child(gpui::div().absolute().left(centre.x - 24).top(centre.y - 14).size(48, 28).rounded(6)
		.bg(0x27272AFF).border(1).border_color(0x52525BFF).center()
		.child(label("server", MUTED, 11)));
	for (int i = 0; i < net.node_count; i++) canvas = canvas.child(node_disc(&net.nodes[i], at[i], radius, net.nodes[i].player == g_selected));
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
	bool spatial = g_spatial || netview::is_spatial(net);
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
				.bg(g >= 0 && net.groups[g].publishers ? (color & 0xFFFFFF00) | 0x14 : 0x141417FF)
				.border(subscribed ? 2 : 1).border_color(subscribed ? 0xFFFFFFCC : (color & 0xFFFFFF00) | 0x40)
				.child(gpui::div().absolute().left(5).top(3)
					.child(label(string::tformat("%d", cell), (color & 0xFFFFFF00) | 0x99, 9)));
			canvas = canvas.child(tile_box);
		}
	}
	gpui::Element ink = new_ink(size);
	canvas = canvas.child(ink);
	if (!spatial)
	{
		// One movement group for everyone: a hub, with a spoke for each member.
		netview::Point hub = { size / 2, size / 2 };
		for (int i = 0; i < net.node_count; i++) add_line(&ink, hub, at[i], 0x60A5FA40, 1, 30, radius + 2);
		canvas = canvas.child(gpui::div().absolute().left(hub.x - 30).top(hub.y - 14).size(60, 28).rounded(14)
			.bg(0x1E3A5FFF).border(1).border_color(ACCENT).center()
			.child(label("global", INK, 11)));
	}
	for (int i = 0; i < net.link_count; i++)
	{
		netview::Link* l = &net.links[i];
		if (l.pending) continue;
		netview::Grant* g = &net.grants[l.route_grant];
		bool focus = !g_selected || net.nodes[g.from].player == g_selected || net.nodes[g.to].player == g_selected;
		add_flow(&ink, at[g.from], at[g.to], netview::group_color(g.group), radius + 3, focus, net.nodes[g.from].player > net.nodes[g.to].player, l.a_to_b && l.b_to_a);
	}
	for (int i = 0; i < net.node_count; i++) canvas = canvas.child(node_disc(&net.nodes[i], at[i], radius, net.nodes[i].player == g_selected));
	return canvas;
}

// One short line under the canvas.
fn gpui::Element render_legend(netview::Snapshot* net)
{
	gpui::Element legend = gpui::div().flex().flex_wrap(1).gap_x(12).gap_y(2).items_center();
	if (g_view == View.WORLD)
	{
		return legend.child(swatch(PEER_LINK, "››› one way · ||| both ways"))
			.child(label("click a player", FAINT, 11));
	}
	if (g_topology == Topology.CONNECTIONS)
	{
		return legend.child(swatch(STAR_LINK, "to server"))
			.child(swatch(PEER_LINK, "››› one way · ||| both ways"))
			.child(swatch(PENDING_LINK, "introduced"));
	}
	return legend.child(swatch(ACCENT, "group"))
		.child(label("››› one way · ||| both ways · outlines show subscriptions", FAINT, 11));
}

// ---- Side panel -------------------------------------------------------------------------------

fn gpui::Element render_inspector(netview::Snapshot* net)
{
	int index = g_selected ? net.node_of_player(g_selected) : -1;
	if (index < 0) return gpui::div();
	netview::Node* n = &net.nodes[index];
	gpui::Element box = gpui::div().flex().flex_col().gap(5).padding(10).rounded(8).bg(SURFACE)
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::div().size(12, 12).rounded(3).bg(n.color))
			.child(label(string::tformat("Player %d", n.player), INK, 13).text_weight(600))
			.child(gpui::div().flex_1())
			.child(small_button("×", &clear_selection)))
		.child(row("Mode", netview::mode_name(n.mode)))
		.child(row("Server RTT", ms_text(n.rtt_us)))
		.child(row("Publishes in", n.publication ? netview::group_name(n.publication) : "nothing"));
	int shown;
	for (int i = 0; i < net.grant_count && shown < 8; i++)
	{
		netview::Grant* g = &net.grants[i];
		if (g.from != index && g.to != index) continue;
		shown++;
		bool out = g.from == index;
		box = box.child(gpui::div().flex().items_center().gap(6)
			.child(gpui::div().size(7, 7).rounded(4).bg(netview::group_color(g.group)))
			.child(label(out ? string::tformat("→ %d", net.nodes[g.to].player) : string::tformat("← %d", net.nodes[g.from].player), INK, 12)));
	}
	if (!shown) box = box.child(label("No direct routes: everything via the server.", FAINT, 11));
	return box;
}

fn gpui::Element render_counters(netview::Snapshot* net)
{
	lmp::ServerMetrics* m = &net.metrics;
	gpui::Element box = gpui::div().flex().flex_col().gap(5).padding(10).rounded(8).bg(SURFACE)
		.child(row("Inputs", string::tformat("%.0f/s", net.rates.inputs)))
		.child(row("Routes", string::tformat("%d active · %d transfers", net.grant_count, m.transfers)));
	if (m.relayed) box = box.child(row("Relayed", string::tformat("%.0f/s", net.rates.relayed)));
	if (m.submissions) box = box.child(row("List ops", string::tformat("%.0f/s", net.rates.submissions)));
	if (m.rejected || m.invalid) box = box.child(row("Rejected / invalid", string::tformat("%d / %d", m.rejected, m.invalid), WARN));
	return box;
}

fn gpui::Element render_controls_panel()
{
	int applied = mem::@atomic_load(g_processing_delay_ms);
	bool relay = mem::@atomic_load(g_relay_enabled);
	gpui::Element head = gpui::button(g_show_controls ? "Controls ▾" : "Controls ▸").flex_none().height(26).padding_x(10)
		.rounded(6).text_size(12).bg(SURFACE).text_color(MUTED).hover_bg(SURFACE_2).hover_text_color(INK)
		.on_click(&toggle_controls);
	if (!g_show_controls) return gpui::div().flex().child(head);
	gpui::Element box = gpui::div().flex().flex_col().gap(6).padding(10).rounded(8).bg(SURFACE).child(head)
		.child(label("Processing delay (ms)", MUTED, 12))
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::input("processing-delay").width(72).height(30).text_size(13).value(g_processing_delay.value())
				.on_change(&processing_delay_changed).on_submit(&submit_processing_delay))
			.child(small_button("Apply", &apply_processing_delay, true)))
		.child(label(g_processing_delay.invalid ? string::tformat("Enter 0 to %d ms.", shared::MAX_DELAY_MS)
			: string::tformat("Active: %d ms", applied), g_processing_delay.invalid ? WARN : FAINT, 11))
		.child(label("Server send delay (ms) / loss (%)", MUTED, 12))
		.child(gpui::div().flex().items_center().gap(8)
			.child(gpui::input("live-delay").width(64).height(30).text_size(13).value(g_live_delay.value())
				.on_change(&live_delay_changed).on_submit(&submit_live_delay))
			.child(gpui::input("live-loss").width(56).height(30).text_size(13).value(g_live_loss.value())
				.on_change(&live_loss_changed).on_submit(&submit_live_loss))
			.child(small_button("Set", &apply_live_impairment_clicked, true)))
		.child(label(g_live_invalid ? "Delay 0 or more, loss 0 to 100." :
			string::tformat("Active: %d ms, %d%% loss (server path only)",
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
	gpui::Element box = gpui::div().flex().flex_col().gap(3).padding(10).rounded(8).bg(SURFACE)
		.child(gpui::div().flex().items_center()
			.child(label("Activity", INK, 12).text_weight(600).flex_1())
			.child(small_button("Clear", &clear_feed)));
	if (!net.feed_count) return box.child(label("Nothing yet.", FAINT, 11));
	for (int age = 0; age < net.feed_count && age < 10; age++)
	{
		netview::Activity* e = net.recent(age);
		uint color;
		switch (e.kind)
		{
			case GRANT: color = PEER_LINK;
			case TRANSFER: color = ACCENT;
			case END: color = 0xFDBA74FF;
			case INTRODUCE: color = PENDING_LINK;
			default: color = MUTED;
		}
		box = box.child(label(e.describe(), color, 11));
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
	(void)pending;
	bool spatial = netview::is_spatial(net) || g_spatial;
	gpui::Element chips = gpui::div().flex().flex_wrap(1).gap(6).items_center()
		.child(chip(string::tformat("%d players", state.count), INK))
		.child(chip(string::tformat("%d peer links", links), links ? PEER_LINK : MUTED));
	if (spatial) chips = chips.child(chip("spatial", ACCENT));
	gpui::Element title = gpui::div().flex().items_center().gap(10).min_width(0)
		.child(label("LMP Server", INK, 15).text_weight(700).flex_none());
	if (layout.one_row_header || layout.compact) title = title.child(label(string::tformat(":%d", g_port), FAINT, 12).flex_none());
	gpui::Element tabs = gpui::div().flex().gap(6).flex_none()
		.child(tab("World", g_view == View.WORLD, &show_world))
		.child(tab("Network", g_view == View.NETWORK, &show_network))
		.child(small_button(g_show_panel ? "Hide details" : "Details", &toggle_panel));
	gpui::Element header = gpui::div().width_full().height(layout.header).flex_none().bg(SURFACE).padding_x(16).overflow_hidden();
	if (layout.one_row_header)
	{
		return header.flex().items_center().gap(12).child(title).child(chips).child(gpui::div().flex_1()).child(tabs);
	}
	if (layout.compact)
	{
		return header.flex().flex_col().justify_center().gap(6).child(title).child(chips).child(tabs);
	}
	return header.flex().flex_col().justify_center().gap(8)
		.child(gpui::div().flex().items_center().justify_between().gap(8).child(title).child(tabs))
		.child(chips);
}

fn gpui::Element render_panel(netview::Snapshot* net)
{
	return gpui::div().flex().flex_col().gap(8).padding(10)
		.child(render_inspector(net))
		.child(render_counters(net))
		.child(render_controls_panel())
		.child(render_feed(net));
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
	netview::Layout layout = netview::layout_for(width, height, g_view == View.NETWORK, HEADER_HEIGHT, g_show_panel ? PANEL_WIDTH : 0);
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
		gpui::Element bar = gpui::div().flex().gap(8).justify_center().width(size)
			.child(tab("Connections", g_topology == Topology.CONNECTIONS, &show_connections))
			.child(tab("Interests", g_topology == Topology.INTERESTS, &show_interests));
		main = main.child(bar);
	}
	main = main.child(canvas).child(gpui::div().width(size).child(render_legend(net)));

	gpui::Element body;
	// Only build attached elements. GPUI rejects unreachable nodes with status -13.
	if (!g_show_panel && !layout.narrow)
	{
		body = gpui::div().width_full().flex_1().flex().overflow_hidden().child(main.flex_1());
	}
	else if (layout.narrow)
	{
		// One column: canvas, then the panel, scrolling together.
		gpui::Element column = gpui::div().width_full().flex().flex_col().child(main.flex_none());
		if (g_show_panel) column = column.child(render_panel(net).flex_none());
		body = gpui::scroll("server-body").width_full().flex_1().scroll_y().child(column);
	}
	else
	{
		body = gpui::div().width_full().flex_1().flex().overflow_hidden().child(main)
			.child(gpui::scroll("server-panel").width(PANEL_WIDTH).flex_none().height_full().scroll_y().child(render_panel(net)));
	}
	return gpui::div().size_full().flex().flex_col().overflow_hidden().bg(BACKGROUND)
		.child(render_header(&state, net, &layout))
		.child(body);
}
