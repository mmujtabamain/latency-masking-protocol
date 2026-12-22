module lmp_test_netview;

import lmp;
import netview;
import shared;
import std::math;

// The server window's topology model: captured from a real ServerCore with sessions,
// memberships, introductions and grants, and diffed into the activity feed.

fn lmp::ServerCore* new_core()
{
	lmp::ServerCore* core = mem::new(lmp::ServerCore);
	core.init(lmp::default_config(), 7, {});
	ulong[2] groups = { shared::GLOBAL_GROUP, shared::CELL_GROUP_BASE + 12 };
	assert(core.register_stream(shared::MOVEMENT_STREAM, lmp::Policy.COVERED, groups[..], 16));
	return core;
}

fn void free_core(lmp::ServerCore* core)
{
	core.free();
	mem::free(core);
}

// Connects player `player` on conn `conn`, publishing and subscribing in `group`.
fn int join(lmp::ServerCore* core, int conn, int player, ulong group, char mode = lmp::MODE_PEERS)
{
	assert(core.on_connect(conn, player, 0x7f000001, (ushort)(40000 + conn)));
	int slot = core.slot_of_conn(conn);
	core.sessions[slot].mode = mode;
	core.sessions[slot].hello = true;
	core.subscribe(slot, group, lmp::ROLE_PUBLISH, 0);
	core.subscribe(slot, group, lmp::ROLE_SUBSCRIBE, 0);
	return slot;
}

fn void capture_builds_nodes_links_groups_and_grants() @test
{
	lmp::ServerCore* core = new_core();
	defer free_core(core);
	int a = join(core, 3, 30, shared::GLOBAL_GROUP);
	int b = join(core, 1, 10, shared::GLOBAL_GROUP, lmp::MODE_RELAY);
	int c = join(core, 2, 20, shared::GLOBAL_GROUP);
	core.sessions[a].rtt = 12_000;
	assert(core.grant(a, c, shared::GLOBAL_GROUP, 0));
	assert(core.grant(c, a, shared::GLOBAL_GROUP, 0));
	core.disc.introductions[0] = { .used = true, .pair = 5, .a = b, .b = c, .expires = 1_000_000 };

	netview::Seed[3] seeds = {
		{ .conn = 3, .player = 30, .x = 100, .y = 200, .cell = 5, .color = 0x11223344 },
		{ .conn = 1, .player = 10, .x = 10, .y = 20, .cell = 0, .color = 0x55667788 },
		{ .conn = 2, .player = 20, .x = 500, .y = 500, .cell = 12, .color = 0x99AABBCC },
	};
	netview::Snapshot snap;
	snap.capture(core, seeds[..], 1000);

	assert(snap.node_count == 3);
	// Ordered by player id, with positions from the seeds and the session's details.
	assert(snap.nodes[0].player == 10 && snap.nodes[1].player == 20 && snap.nodes[2].player == 30);
	assert(snap.nodes[2].x == 100 && snap.nodes[2].cell == 5 && snap.nodes[2].rtt_us == 12_000);
	assert(snap.nodes[0].mode == lmp::MODE_RELAY);
	assert(snap.nodes[2].publication == shared::GLOBAL_GROUP && snap.nodes[2].subscription_count == 1);
	assert(snap.nodes[2].grants_out == 1 && snap.nodes[2].grants_in == 1);

	assert(snap.grant_count == 2);
	// One physical link 20-30 carrying both directions, and one pending introduction 10-20.
	assert(snap.link_count == 2);
	int both = snap.link_index(1, 2, false);
	int pending = snap.link_index(0, 1, false);
	assert(both >= 0 && pending >= 0);
	assert(!snap.links[both].pending && snap.links[both].a_to_b && snap.links[both].b_to_a);
	assert(snap.nodes[snap.grants[snap.links[both].route_grant].from].player == 20);
	assert(snap.links[pending].pending && !snap.links[pending].a_to_b && !snap.links[pending].b_to_a);

	assert(snap.group_count == 1 && snap.groups[0].id == shared::GLOBAL_GROUP);
	assert(snap.groups[0].publishers == 3 && snap.groups[0].subscribers == 3 && snap.groups[0].grants == 2);
	// The first capture is the baseline: nothing in the feed.
	assert(snap.feed_count == 0);
}

fn void capture_logs_joins_grants_transfers_ends_and_leaves() @test
{
	lmp::ServerCore* core = new_core();
	defer free_core(core);
	ulong cell = shared::CELL_GROUP_BASE + 12;
	int a = join(core, 0, 1, shared::GLOBAL_GROUP);
	int b = join(core, 1, 2, shared::GLOBAL_GROUP);
	core.subscribe(b, cell, lmp::ROLE_SUBSCRIBE, 0);
	netview::Snapshot snap;
	snap.capture(core, {}, 0);

	int c = join(core, 2, 3, shared::GLOBAL_GROUP);
	ulong first = core.grant(a, b, shared::GLOBAL_GROUP, 0);
	assert(first);
	snap.capture(core, {}, 500_000);
	assert(snap.feed_count == 2);
	assert(snap.recent(1).kind == netview::ActivityKind.JOIN && snap.recent(1).a == 3);
	netview::Activity* granted = snap.recent(0);
	assert(granted.kind == netview::ActivityKind.GRANT && granted.a == 1 && granted.b == 2 && granted.group == shared::GLOBAL_GROUP);
	assert(granted.describe() == "P1 → P2 opened in global");

	// The publisher moves to the cell: the server replaces the grant on the same route.
	assert(core.move_publication(a, shared::MOVEMENT_STREAM, shared::GLOBAL_GROUP, cell, 600_000));
	snap.capture(core, {}, 1_000_000);
	netview::Activity* moved = snap.recent(0);
	assert(moved.kind == netview::ActivityKind.TRANSFER && moved.a == 1 && moved.b == 2);
	assert(moved.from_group == shared::GLOBAL_GROUP && moved.group == cell);
	assert(moved.describe() == "P1 → P2 moved global → cell 12");
	netview::Activity same = { .kind = netview::ActivityKind.TRANSFER, .a = 1, .b = 2, .group = cell, .from_group = cell };
	assert(same.describe() == "P1 → P2 renewed in cell 12");

	// The recipient leaves: its grant ends and it is gone.
	core.on_disconnect(1, 1_200_000);
	snap.capture(core, {}, 1_500_000);
	assert(snap.node_count == 2 && snap.grant_count == 0);
	bool ended;
	bool left;
	for (int i = 0; i < snap.feed_count; i++)
	{
		netview::Activity* e = snap.recent(i);
		if (e.kind == netview::ActivityKind.END && e.a == 1 && e.b == 2) ended = true;
		if (e.kind == netview::ActivityKind.LEAVE && e.a == 2) left = true;
	}
	assert(ended && left);
	(void)c;
}

fn void feed_is_a_bounded_ring_newest_first() @test
{
	netview::Snapshot snap;
	for (int i = 0; i < netview::FEED + 5; i++) snap.log(i, netview::ActivityKind.JOIN, i);
	assert(snap.feed_count == netview::FEED);
	assert(snap.recent(0).a == netview::FEED + 4);
	assert(snap.recent(netview::FEED - 1).a == 5);
	assert(snap.recent(netview::FEED) == null);
	snap.clear_feed();
	assert(snap.feed_count == 0 && snap.recent(0) == null);
}

fn void rates_are_smoothed_per_second() @test
{
	lmp::ServerCore* core = new_core();
	defer free_core(core);
	netview::Snapshot snap;
	snap.capture(core, {}, 0);
	core.metrics.submissions += 60;
	snap.capture(core, {}, 500_000, 30);
	// First interval: 60 in 0.5 s smoothed from 0 with weight 0.3 is 36/s; 30 inputs make 18/s.
	assert(math::abs(snap.rates.submissions - 36.0) < 1e-9);
	assert(math::abs(snap.rates.inputs - 18.0) < 1e-9 && snap.inputs == 30);
	snap.capture(core, {}, 1_000_000);
	assert(snap.rates.submissions < 36.0);
}

fn void dotted_segments_and_arrows_respect_trim_and_spacing() @test
{
	netview::Point[64] out;
	int n = netview::dots({ 0, 0 }, { 100, 0 }, 10, 15, 25, out[..]);
	// From 15 to 75 inclusive every 10 units.
	assert(n == 7);
	assert(out[0].x == 15 && out[6].x == 75 && out[3].y == 0);
	assert(netview::dots({ 0, 0 }, { 30, 0 }, 10, 15, 20, out[..]) == 0);
	assert(netview::dots({ 0, 0 }, { 1000, 0 }, 1, 0, 0, out[..]) == 64);

	int h = netview::arrow_head({ 0, 0 }, { 100, 0 }, 20, 8, out[..]);
	assert(h == 5);
	assert(out[0].x == 80 && out[0].y == 0);
	// Arms sit behind the tip and on both sides of the segment.
	assert(out[1].x < 80 && out[2].x < 80 && out[1].y == -out[2].y && out[1].y != 0);

	netview::Point a = { 0, 0 };
	netview::Point b = { 10, 0 };
	netview::offset_pair(&a, &b, 3);
	assert(a.y == 3 && b.y == 3 && a.x == 0);
}

fn void layouts_place_nodes_on_rings_and_in_cells() @test
{
	netview::Point top = netview::ring(4, 0, 50, 50, 10);
	assert(math::abs(top.x - 50) < 1e-4 && math::abs(top.y - 40) < 1e-4);
	netview::Point right = netview::ring(4, 1, 50, 50, 10);
	assert(math::abs(right.x - 60) < 1e-4 && math::abs(right.y - 50) < 1e-4);

	netview::Snapshot snap;
	snap.node_count = 3;
	snap.nodes[0].publication = shared::CELL_GROUP_BASE + 0;
	snap.nodes[1].publication = shared::CELL_GROUP_BASE + 24;
	snap.nodes[2].publication = shared::CELL_GROUP_BASE + 24;
	assert(netview::is_spatial(&snap));
	// Alone in cell 0: the tile's centre, a little low to clear its label. Cell 24 is the
	// bottom-right tile of 5x5 in a 500 square.
	netview::Point p0 = netview::interest_position(&snap, 0, 500);
	assert(p0.x == 50 && math::abs(p0.y - 58) < 1e-3);
	netview::Point p1 = netview::interest_position(&snap, 1, 500);
	netview::Point p2 = netview::interest_position(&snap, 2, 500);
	assert(p1.x > 400 && p1.y > 400 && p2.x > 400 && p2.y > 400);
	assert(p1.x != p2.x || p1.y != p2.y);

	snap.nodes[0].publication = shared::GLOBAL_GROUP;
	snap.nodes[1].publication = shared::GLOBAL_GROUP;
	snap.nodes[2].publication = shared::GLOBAL_GROUP;
	assert(!netview::is_spatial(&snap));
	netview::Point g = netview::interest_position(&snap, 0, 500);
	assert(math::abs(g.x - 250) < 1e-3 && math::abs(g.y - 70) < 1e-3);
}

fn void names_read_as_words() @test
{
	assert(netview::mode_name(0) == "server only");
	assert(netview::mode_name(lmp::MODE_RELAY) == "relay");
	assert(netview::mode_name(lmp::MODE_PEERS) == "peers");
	assert(netview::mode_name(lmp::MODE_RELAY | lmp::MODE_PEERS) == "relay + peers");
	assert(netview::group_name(shared::GLOBAL_GROUP) == "global");
	assert(netview::group_name(shared::LIST_GROUP) == "list");
	assert(netview::group_name(shared::CELL_GROUP_BASE + 7) == "cell 7");
	assert(netview::group_color(shared::CELL_GROUP_BASE + 1) != netview::group_color(shared::CELL_GROUP_BASE + 2));
}

// The server window's breakpoints: wide (one-row header, side panel), medium (two-row header,
// side panel) and narrow (stacked, the preset's server column), and a canvas that always fits.
fn void window_layout_follows_the_breakpoints() @test
{
	netview::Layout wide = netview::layout_for(1400, 900, false, 52, 320);
	assert(!wide.narrow && wide.one_row_header && wide.header == 52);
	// Side by side the square fits both ways: 900 - 52 - 28 - 24 = 796 tall, 1400 - 320 - 24 wide.
	assert(wide.canvas == 796);

	netview::Layout medium = netview::layout_for(1000, 800, true, 52, 320);
	assert(!medium.narrow && !medium.one_row_header && medium.header == 92);
	assert(medium.canvas <= 1000 - 320 - 24 && medium.canvas <= 800 - 92 - 40 - 28 - 24);

	// The server-1x2 preset column: about 640 x 1000. The canvas takes the width, the panel goes below.
	netview::Layout column = netview::layout_for(640, 1000, true, 52, 320);
	assert(column.narrow && !column.one_row_header);
	assert(column.canvas == 640 - 24);

	// A short, narrow window still gets a usable canvas no wider than the window.
	netview::Layout small = netview::layout_for(420, 300, true, 52, 320);
	assert(small.narrow && small.compact && small.header == 124);
	for (int i = 0; i < 2; i++)
	{
		float width = i == 0 ? 838 : 556;
		netview::Layout visible = netview::layout_for(width, 916, true, 52, 280);
		netview::Layout hidden = netview::layout_for(width, 916, true, 52, 0);
		assert(visible.narrow && !visible.compact);
		assert(visible.canvas == hidden.canvas && visible.canvas <= width - 24);
	}
	assert(netview::layout_for(519, 600, false, 52, 0).compact);
	assert(!netview::layout_for(520, 600, false, 52, 0).compact);
	assert(small.canvas >= 160 && small.canvas <= 420 - 24);
	// With the side panel hidden the canvas takes the full width.
	netview::Layout wide_open = netview::layout_for(1000, 1400, false, 52, 0);
	assert(wide_open.canvas == 1000 - 24);
	// Never below the minimum even when nothing fits.
	assert(netview::layout_for(100, 100, false, 52, 320).canvas == 160);
}

fn void chevron_rows_point_from_publisher_to_recipient() @test
{
	netview::Point[60] out;
	// 100 long, trims 10 and 10 leave 80; size 4, spacing 8: (80 - 4) / 8 + 1 = 10 chevrons.
	int n = netview::chevrons({ 0, 0 }, { 100, 0 }, 10, 10, 8, 4, out[..]);
	assert(n == 10);
	for (int k = 0; k < n; k++)
	{
		netview::Point arm = out[k * 3];
		netview::Point tip = out[k * 3 + 1];
		netview::Point other = out[k * 3 + 2];
		// Every tip is ahead of its arms toward b, arms on both sides, all inside the trims.
		assert(tip.x > arm.x && tip.x > other.x && tip.y == 0);
		assert(arm.y == -other.y && arm.y != 0);
		assert(arm.x >= 10 - 1e-3 && tip.x <= 90 + 1e-3);
		if (k) assert(math::abs(tip.x - out[k * 3 - 2].x - 8) < 1e-3, "evenly spaced");
	}
	// Reversed: tips point toward the new b.
	assert(netview::chevrons({ 100, 0 }, { 0, 0 }, 10, 10, 8, 4, out[..]) == 10);
	assert(out[1].x < out[0].x);
	// Bounded by the output, including partial slots up to the trim.
	assert(netview::chevrons({ 0, 0 }, { 1000, 0 }, 0, 0, 2, 4, out[..]) == 20);
	assert(netview::chevrons({ 0, 0 }, { 22, 0 }, 10, 10, 8, 4, out[..]) == 1);
}

fn void trimmed_segments_stop_at_the_discs() @test
{
	netview::Point from;
	netview::Point to;
	assert(netview::trim({ 0, 0 }, { 100, 0 }, 10, 20, &from, &to));
	assert(from.x == 10 && from.y == 0 && to.x == 80 && to.y == 0);
	assert(netview::trim({ 0, 0 }, { 0, -50 }, 5, 5, &from, &to));
	assert(from.y == -5 && to.y == -45);
	assert(!netview::trim({ 0, 0 }, { 25, 0 }, 10, 20, &from, &to));
}


fn void pointer_turns_to_any_angle() @test
{
	netview::Point[5] p;
	assert(netview::pointer(1, 0, 10, 10, 12, &p));
	assert(math::abs(p[0].x - 4) < 1e-4 && math::abs(p[1].x - 16) < 1e-4, "tail behind, tip ahead");
	assert(p[1].x == p[3].x && p[1].y == p[3].y);
	assert(p[2].x < p[1].x && p[4].x < p[1].x && math::abs(p[2].y + p[4].y - 20) < 1e-4, "barbs behind the tip, mirrored");
	// 30 degrees: the shaft follows the exact angle, not the nearest of eight.
	float angle = (float)math::PI / 6;
	assert(netview::pointer(math::cos(angle), math::sin(angle), 0, 0, 12, &p));
	assert(math::abs(math::atan2(p[1].y - p[0].y, p[1].x - p[0].x) - angle) < 1e-4);
	// A small turn moves the tip a little, not a jump of 45 degrees.
	netview::Point[5] q;
	assert(netview::pointer(math::cos(angle + 0.02f), math::sin(angle + 0.02f), 0, 0, 12, &q));
	assert(math::abs(q[1].x - p[1].x) < 0.2f && math::abs(q[1].y - p[1].y) < 0.2f);
	assert(!netview::pointer(0, 0, 0, 0, 12, &p));
}

fn void chevrons_keep_their_place_as_a_route_changes_length() @test
{
	netview::Point[90] near;
	netview::Point[90] far;
	int n = netview::chevrons({ 0, 0 }, { 100, 0 }, 10, 10, 8, 4, near[..]);
	int m = netview::chevrons({ 0, 0 }, { 103, 0 }, 10, 10, 8, 4, far[..]);
	assert(m >= n);
	// The recipient moved 3 px: every chevron already drawn stays exactly where it was.
	for (int k = 0; k < n * 3; k++) assert(math::abs(near[k].x - far[k].x) < 1e-4 && math::abs(near[k].y - far[k].y) < 1e-4);
	// The first tip sits one chevron in from the publisher's trim, whatever the length.
	assert(math::abs(near[1].x - 14) < 1e-4);
}

fn void world_routes_follow_both_squares_between_network_captures() @test
{
	netview::Snapshot snap;
	snap.node_count = 2;
	snap.nodes[0].player = 7;
	snap.nodes[1].player = 9;
	netview::Grant grant = { .from = 0, .to = 1 };
	shared::WorldState world;
	world.count = 2;
	world.boxes[0].id = 9;
	world.boxes[1].id = 7;
	netview::Point from;
	netview::Point to;
	for (int tick = 0; tick < 6; tick++)
	{
		world.boxes[1].x += 3;
		world.boxes[0].y += 2;
		assert(snap.world_route(&grant, &world, &from, &to));
		assert(from.x == world.boxes[1].x && to.y == world.boxes[0].y);
	}
	world.boxes[0].id = 10;
	assert(!snap.world_route(&grant, &world, &from, &to));
}

fn void opposite_chevrons_share_slots_as_players_move() @test
{
	netview::Point[90] forward;
	netview::Point[90] backward;
	for (int distance = 80; distance <= 104; distance++)
	{
		netview::Point end = { (float)distance, 0 };
		int n = netview::chevrons({ 0, 0 }, end, 10, 12, 9, 3.5f, forward[..]);
		assert(n > 0 && n == netview::chevrons({ 0, 0 }, end, 10, 12, 9, 3.5f, backward[..], true));
		for (int i = 0; i < 3 * n; i += 3)
		{
			assert(forward[i].x == backward[i + 1].x);
			assert(forward[i + 1].x == backward[i].x);
			assert(forward[i].x < forward[i + 1].x);
		}
	}
}

fn void chevron_arms_clip_at_fractional_lengths() @test
{
	netview::Point[4] arm = { { 0, 4 }, { 3, 4 }, { 8, 0 }, { 5, 0 } };
	netview::Point[5] clipped;
	for (int side = -1; side <= 1; side += 2)
	{
		for (int i = 1; i < 32; i++)
		{
			float cut = (float)i * 0.25f;
			int n = netview::clip_arm(arm, { cut, 0 }, { (float)side, 0 }, &clipped);
			assert(n >= 3 && n <= 5);
			int hits;
			foreach (p : clipped[:n])
			{
				assert((p.x - cut) * (float)side <= 1e-5f);
				if (math::abs(p.x - cut) < 1e-5f) hits++;
			}
			assert(hits == 2);
		}
	}
}

fn void two_way_bars_clip_at_the_route_end() @test
{
	assert(netview::bar_width(-1, 3) == 0);
	assert(netview::bar_width(1.25f, 3) == 1.25f);
	assert(netview::bar_width(9, 3) == 3);
}
