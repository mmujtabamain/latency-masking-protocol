module netview;

import lmp;
import shared;
import std::math;

// A copy of what the server knows about the LMP overlay, for the server window. The ENet thread
// captures it from the ServerCore a few times a second; the GUI thread draws from its own copy.
//
// Two topologies come out of it:
//   - connections: every client on the server star, plus the direct peer links. A link exists
//     while either side holds a grant to the other (the route rides one physical connection);
//     an introduction the server made that has no grant yet is a pending link.
//   - interests: who publishes and subscribes in which group, and the directed grants per group.
//
// The server never sees peer RTTs or preview traffic, so neither is shown here as measured.

const int MAX_NODES = shared::MAX_CLIENTS;
const int MAX_GRANTS = 256;
const int MAX_LINKS = 256;
const int MAX_GROUPS = 32;
const int MAX_SUBSCRIPTIONS = 12;
const int FEED = 40;

struct Seed
{
	int conn;      // ENet slot of the player's upstream connection
	int player;    // box id
	float x;
	float y;
	int cell;      // spatial cell, or -1
	uint color;
}

struct Node
{
	int player;
	int conn;
	int slot;               // server core session slot
	ulong session;
	char mode;              // HELLO flags: lmp::MODE_RELAY, lmp::MODE_PEERS
	bool hello;
	long rtt_us;            // client-reported RTT to the server; 0 is unknown
	ushort peer_port;
	float x;
	float y;
	int cell;
	uint color;
	ulong publication;      // movement publication group, or 0
	ulong[MAX_SUBSCRIPTIONS] subscriptions;
	int subscription_count;
	int grants_out;
	int grants_in;
}

struct Grant
{
	ulong id;
	int from;               // node index of the publisher
	int to;                 // node index of the recipient
	ulong group;
	long lease_left_us;
}

struct Link
{
	int a;                  // node indexes, a < b
	int b;
	bool pending;           // introduced, no grant yet
	bool a_to_b;            // a holds a grant to preview to b
	bool b_to_a;
	int route_grant;         // representative grant for drawing this link once
}

struct Group
{
	ulong id;
	int publishers;
	int subscribers;
	int grants;
}

enum ActivityKind : char
{
	JOIN,
	LEAVE,
	INTRODUCE,
	GRANT,
	END,        // a grant was released or revoked
	TRANSFER,   // a grant moved to the publisher's new group on the same route
}

struct Activity
{
	long at;
	ActivityKind kind;
	int a;                  // player ids, 0 when not applicable
	int b;
	ulong group;
	ulong from_group;
}

struct Rates
{
	double inputs;          // movement input batches the server received, per second, smoothed
	double submissions;     // per second, smoothed
	double relayed;
	double grants;
	double revocations;
	double transfers;
}

struct Snapshot
{
	long at;
	Node[MAX_NODES] nodes;
	int node_count;
	Grant[MAX_GRANTS] grants;
	int grant_count;
	Link[MAX_LINKS] links;
	int link_count;
	Group[MAX_GROUPS] groups;
	int group_count;
	lmp::ServerMetrics metrics;
	long inputs;            // movement input batches received so far (the app's counter)
	Rates rates;
	Activity[FEED] feed;    // ring, newest at feed[(feed_head - 1) % FEED]
	int feed_head;
	int feed_count;
	ulong[MAX_LINKS] introductions; // introduction pair ids seen last capture
	int introduction_count;
	bool captured;
}

fn int Snapshot.node_of_slot(&self, int slot)
{
	for (int i = 0; i < self.node_count; i++) if (self.nodes[i].slot == slot) return i;
	return -1;
}

fn int Snapshot.node_of_player(&self, int player)
{
	for (int i = 0; i < self.node_count; i++) if (self.nodes[i].player == player) return i;
	return -1;
}

// Grants update at 10 Hz. Resolve their endpoints against the same 60 Hz frame as the
// squares, by player ID since joins and departures can change the order between captures.
fn bool Snapshot.world_route(&self, Grant* grant, shared::WorldState* world, Point* from, Point* to)
{
	int a = world.box_index(self.nodes[grant.from].player);
	int b = world.box_index(self.nodes[grant.to].player);
	if (a < 0 || b < 0) return false;
	*from = { world.boxes[a].x, world.boxes[a].y };
	*to = { world.boxes[b].x, world.boxes[b].y };
	return true;
}

fn Activity* Snapshot.recent(&self, int age)
{
	if (age < 0 || age >= self.feed_count) return null;
	return &self.feed[(self.feed_head - 1 - age + FEED * 2) % FEED];
}

fn void Snapshot.log(&self, long at, ActivityKind kind, int a, int b = 0, ulong group = 0, ulong from_group = 0)
{
	self.feed[self.feed_head] = { at, kind, a, b, group, from_group };
	self.feed_head = (self.feed_head + 1) % FEED;
	if (self.feed_count < FEED) self.feed_count++;
}

fn void Snapshot.clear_feed(&self)
{
	self.feed_head = 0;
	self.feed_count = 0;
}

fn int Snapshot.link_index(&self, int a, int b, bool create)
{
	int low = a < b ? a : b;
	int high = a < b ? b : a;
	for (int i = 0; i < self.link_count; i++) if (self.links[i].a == low && self.links[i].b == high) return i;
	if (!create || self.link_count == MAX_LINKS) return -1;
	self.links[self.link_count] = { .a = low, .b = high, .pending = true };
	return self.link_count++;
}

fn int Snapshot.group_index(&self, ulong id, bool create)
{
	for (int i = 0; i < self.group_count; i++) if (self.groups[i].id == id) return i;
	if (!create || self.group_count == MAX_GROUPS) return -1;
	self.groups[self.group_count] = { .id = id };
	return self.group_count++;
}

fn double smooth(double previous, double delta, double seconds, bool first)
{
	if (seconds <= 0) return previous;
	double rate = delta / seconds;
	return first ? rate : previous + 0.3 * (rate - previous);
}

// Replaces the topology with the core's current state and appends what changed since the last
// capture to the activity feed. `seeds` gives each connected player's position by ENet slot.
fn void Snapshot.capture(&self, lmp::ServerCore* core, Seed[] seeds, long now, long inputs = 0)
{
	Snapshot previous_topology;
	// Keep only what the diff needs from the last capture (the copy is small and bounded).
	previous_topology.node_count = self.node_count;
	previous_topology.nodes[:self.node_count] = self.nodes[:self.node_count];
	previous_topology.grant_count = self.grant_count;
	previous_topology.grants[:self.grant_count] = self.grants[:self.grant_count];
	bool first = !self.captured;
	double seconds = first ? 0 : (double)(now - self.at) / 1_000_000.0;
	lmp::ServerMetrics before = self.metrics;
	long inputs_before = self.inputs;

	self.node_count = 0;
	self.grant_count = 0;
	self.link_count = 0;
	self.group_count = 0;

	for (int slot = 0; slot < lmp::MAX_SESSIONS && self.node_count < MAX_NODES; slot++)
	{
		lmp::SessionRec* s = &core.sessions[slot];
		if (!s.used) continue;
		Node n = {
			.player = s.player, .conn = s.conn, .slot = slot, .session = s.id, .mode = s.mode, .hello = s.hello,
			.rtt_us = s.rtt, .peer_port = s.peer_port, .cell = -1, .color = shared::box_color(s.player),
			.publication = core.stream_count ? s.publication_group[0] : 0,
		};
		foreach (seed : seeds)
		{
			if (seed.conn != s.conn) continue;
			n.x = seed.x;
			n.y = seed.y;
			n.cell = seed.cell;
			n.color = seed.color;
		}
		n.subscription_count = core.index.groups_of(slot, lmp::ROLE_SUBSCRIBE, n.subscriptions[..]);
		self.nodes[self.node_count++] = n;
	}
	// Stable order by player id, so layouts do not jump between captures.
	for (int i = 1; i < self.node_count; i++)
	{
		Node n = self.nodes[i];
		int j = i - 1;
		while (j >= 0 && self.nodes[j].player > n.player)
		{
			self.nodes[j + 1] = self.nodes[j];
			j--;
		}
		self.nodes[j + 1] = n;
	}

	for (int i = 0; i < lmp::MAX_GRANTS && self.grant_count < MAX_GRANTS; i++)
	{
		lmp::GrantRec* g = &core.grants[i];
		if (!g.used) continue;
		int from = self.node_of_slot(g.publisher);
		int to = self.node_of_slot(g.subscriber);
		if (from < 0 || to < 0) continue;
		self.grants[self.grant_count++] = { g.id, from, to, g.group, g.lease_until - now };
		self.nodes[from].grants_out++;
		self.nodes[to].grants_in++;
		int link = self.link_index(from, to, true);
		if (link >= 0)
		{
			Link* l = &self.links[link];
			// Prefer the lower player ID's group for reciprocal links, independent of capture order.
			if (l.pending || self.nodes[from].player < self.nodes[to].player) l.route_grant = self.grant_count - 1;
			l.pending = false;
			if (from == l.a) { l.a_to_b = true; } else { l.b_to_a = true; }
		}
		int group = self.group_index(g.group, true);
		if (group >= 0) self.groups[group].grants++;
	}

	int introduction_count;
	ulong[MAX_LINKS] introductions;
	for (int i = 0; i < lmp::MAX_INTRODUCTIONS; i++)
	{
		lmp::Introduction* intro = &core.disc.introductions[i];
		if (!intro.used) continue;
		int a = self.node_of_slot(intro.a);
		int b = self.node_of_slot(intro.b);
		if (a < 0 || b < 0) continue;
		(void)self.link_index(a, b, true);
		if (introduction_count < MAX_LINKS) introductions[introduction_count++] = intro.pair;
		bool seen;
		for (int k = 0; k < self.introduction_count; k++) if (self.introductions[k] == intro.pair) seen = true;
		if (!seen && !first) self.log(now, ActivityKind.INTRODUCE, self.nodes[a].player, self.nodes[b].player);
	}
	self.introductions[:introduction_count] = introductions[:introduction_count];
	self.introduction_count = introduction_count;

	for (sz i = 0; i < core.index.groups.len(); i++)
	{
		lmp::GroupSlot* slot = core.index.groups.get_ref(i);
		if (!slot.publishers.len() && !slot.subscribers.len()) continue;
		int group = self.group_index(slot.id, true);
		if (group < 0) break;
		self.groups[group].publishers = (int)slot.publishers.len();
		self.groups[group].subscribers = (int)slot.subscribers.len();
	}
	// Groups in id order: the global and list groups first, then the cells.
	for (int i = 1; i < self.group_count; i++)
	{
		Group g = self.groups[i];
		int j = i - 1;
		while (j >= 0 && self.groups[j].id > g.id)
		{
			self.groups[j + 1] = self.groups[j];
			j--;
		}
		self.groups[j + 1] = g;
	}

	if (!first)
	{
		// Joins and leaves.
		for (int i = 0; i < self.node_count; i++)
		{
			bool known;
			for (int k = 0; k < previous_topology.node_count; k++) if (previous_topology.nodes[k].session == self.nodes[i].session) known = true;
			if (!known) self.log(now, ActivityKind.JOIN, self.nodes[i].player);
		}
		for (int k = 0; k < previous_topology.node_count; k++)
		{
			bool still;
			for (int i = 0; i < self.node_count; i++) if (previous_topology.nodes[k].session == self.nodes[i].session) still = true;
			if (!still) self.log(now, ActivityKind.LEAVE, previous_topology.nodes[k].player);
		}
		// Grants: an ended grant and a new one on the same directed pair in one capture is a transfer.
		bool[MAX_GRANTS] paired;
		for (int k = 0; k < previous_topology.grant_count; k++)
		{
			Grant* old = &previous_topology.grants[k];
			bool still;
			for (int i = 0; i < self.grant_count; i++) if (self.grants[i].id == old.id) still = true;
			if (still) continue;
			int from_player = previous_topology.nodes[old.from].player;
			int to_player = previous_topology.nodes[old.to].player;
			bool transferred;
			for (int i = 0; i < self.grant_count; i++)
			{
				Grant* g = &self.grants[i];
				if (paired[i] || self.nodes[g.from].player != from_player || self.nodes[g.to].player != to_player) continue;
				bool is_new = true;
				for (int j = 0; j < previous_topology.grant_count; j++) if (previous_topology.grants[j].id == g.id) is_new = false;
				if (!is_new) continue;
				paired[i] = true;
				transferred = true;
				self.log(now, ActivityKind.TRANSFER, from_player, to_player, g.group, old.group);
				break;
			}
			if (!transferred) self.log(now, ActivityKind.END, from_player, to_player, old.group);
		}
		for (int i = 0; i < self.grant_count; i++)
		{
			if (paired[i]) continue;
			bool known;
			for (int k = 0; k < previous_topology.grant_count; k++) if (previous_topology.grants[k].id == self.grants[i].id) known = true;
			if (!known)
			{
				self.log(now, ActivityKind.GRANT, self.nodes[self.grants[i].from].player,
					self.nodes[self.grants[i].to].player, self.grants[i].group);
			}
		}
	}

	self.metrics = core.metrics;
	self.inputs = inputs;
	if (!first)
	{
		self.rates.inputs = smooth(self.rates.inputs, (double)(inputs - inputs_before), seconds, false);
		self.rates.submissions = smooth(self.rates.submissions, (double)(self.metrics.submissions - before.submissions), seconds, false);
		self.rates.relayed = smooth(self.rates.relayed, (double)(self.metrics.relayed - before.relayed), seconds, false);
		self.rates.grants = smooth(self.rates.grants, (double)(self.metrics.grants - before.grants), seconds, false);
		self.rates.revocations = smooth(self.rates.revocations, (double)(self.metrics.revocations - before.revocations), seconds, false);
		self.rates.transfers = smooth(self.rates.transfers, (double)(self.metrics.transfers - before.transfers), seconds, false);
	}
	self.at = now;
	self.captured = true;
}

// ---- Wording ----------------------------------------------------------------------------------

fn String mode_name(char mode)
{
	bool relay = (mode & lmp::MODE_RELAY) != 0;
	bool peers = (mode & lmp::MODE_PEERS) != 0;
	if (relay && peers) return "relay + peers";
	if (peers) return "peers";
	if (relay) return "relay";
	return "server only";
}

// "global", "list", "cell 12" or the raw id.
fn String group_name(ulong group)
{
	if (group == shared::GLOBAL_GROUP) return "global";
	if (group == shared::LIST_GROUP) return "list";
	if (group >= shared::CELL_GROUP_BASE && group < shared::CELL_GROUP_BASE + shared::CELLS)
	{
		return string::tformat("cell %d", (int)(group - shared::CELL_GROUP_BASE));
	}
	return string::tformat("group %d", group);
}

fn String Activity.describe(&self)
{
	switch (self.kind)
	{
		case JOIN: return string::tformat("P%d joined", self.a);
		case LEAVE: return string::tformat("P%d left", self.a);
		case INTRODUCE: return string::tformat("P%d ↔ P%d introduced", self.a, self.b);
		case GRANT: return string::tformat("P%d → P%d opened in %s", self.a, self.b, group_name(self.group));
		case END: return string::tformat("P%d → P%d closed", self.a, self.b);
		case TRANSFER:
			if (self.from_group == self.group) return string::tformat("P%d → P%d renewed in %s", self.a, self.b, group_name(self.group));
			return string::tformat("P%d → P%d moved %s → %s", self.a, self.b, group_name(self.from_group), group_name(self.group));
	}
}

// A stable, distinct colour per group (RGBA), so arrows of one group read as one family.
fn uint group_color(ulong group)
{
	if (group == shared::GLOBAL_GROUP) return 0x60A5FAFF;
	if (group == shared::LIST_GROUP) return 0xF472B6FF;
	const uint[8] PALETTE = { 0x34D399FF, 0xFBBF24FF, 0xA78BFAFF, 0xF87171FF, 0x22D3EEFF, 0xA3E635FF, 0xFB923CFF, 0xE879F9FF };
	return PALETTE[(group * 5 + group / 8) % 8];
}

// ---- Layout -----------------------------------------------------------------------------------

struct Point
{
	float x;
	float y;
}

// Node `index` of `count` on a circle, starting at the top, clockwise.
fn Point ring(int count, int index, float cx, float cy, float radius)
{
	if (count <= 0) return { cx, cy };
	float angle = (float)(-math::PI / 2 + 2 * math::PI * index / count);
	return { cx + radius * math::cos(angle), cy + radius * math::sin(angle) };
}

// Points spaced `spacing` apart along a→b, leaving `trim_a` and `trim_b` clear at the ends (for
// the node discs). Returns how many were written. GPUI has no line primitive: links are dotted.
fn int dots(Point a, Point b, float spacing, float trim_a, float trim_b, Point[] out)
{
	float dx = b.x - a.x;
	float dy = b.y - a.y;
	float length = math::sqrt(dx * dx + dy * dy);
	if (length <= trim_a + trim_b || spacing <= 0) return 0;
	float ux = dx / length;
	float uy = dy / length;
	int n;
	for (float d = trim_a; d <= length - trim_b + 0.01f && n < out.len; d += spacing)
	{
		out[n++] = { a.x + ux * d, a.y + uy * d };
	}
	return n;
}

// A chevron pointing at b, `trim` short of it: the tip and two arms of `arm` points each.
fn int arrow_head(Point a, Point b, float trim, float size, Point[] out)
{
	float dx = b.x - a.x;
	float dy = b.y - a.y;
	float length = math::sqrt(dx * dx + dy * dy);
	if (length <= trim + size || out.len < 5) return 0;
	float ux = dx / length;
	float uy = dy / length;
	Point tip = { b.x - ux * trim, b.y - uy * trim };
	int n;
	out[n++] = tip;
	for (int k = 1; k <= 2; k++)
	{
		float back = size * k / 2;
		float side = size * k / 2 * 0.75f;
		out[n++] = { tip.x - ux * back - uy * side, tip.y - uy * back + ux * side };
		out[n++] = { tip.x - ux * back + uy * side, tip.y - uy * back - ux * side };
	}
	return n;
}

// An arrow `size` across, centred on (cx, cy) and pointing along (dx, dy) at any angle, as five
// points for one stroked path: tail, tip, one barb, back to the tip, the other barb. Drawn instead
// of a font arrow, which can only show eight directions. False when (dx, dy) has no direction.
fn bool pointer(float dx, float dy, float cx, float cy, float size, Point[5]* out)
{
	float length = math::sqrt(dx * dx + dy * dy);
	if (length < 1e-6f) return false;
	float ux = dx / length;
	float uy = dy / length;
	float half = size / 2;
	float barb = size * 0.38f;
	Point tip = { cx + ux * half, cy + uy * half };
	(*out)[0] = { cx - ux * half, cy - uy * half };
	(*out)[1] = tip;
	(*out)[2] = { tip.x - ux * barb - uy * barb, tip.y - uy * barb + ux * barb };
	(*out)[3] = tip;
	(*out)[4] = { tip.x - ux * barb + uy * barb, tip.y - uy * barb - ux * barb };
	return true;
}

// The part of a→b left after cutting `trim_a` and `trim_b` off its ends (so a line stops at the
// edge of the node discs). False when nothing is left.
fn bool trim(Point a, Point b, float trim_a, float trim_b, Point* from, Point* to)
{
	float dx = b.x - a.x;
	float dy = b.y - a.y;
	float length = math::sqrt(dx * dx + dy * dy);
	if (length <= trim_a + trim_b) return false;
	float ux = dx / length;
	float uy = dy / length;
	*from = { a.x + ux * trim_a, a.y + uy * trim_a };
	*to = { b.x - ux * trim_b, b.y - uy * trim_b };
	return true;
}

// A two-way route uses perpendicular bars. Only the last bar can be partially visible.
fn float bar_width(float remaining, float thickness)
{
	return math::max(0.0f, math::min(remaining, thickness));
}

// A route drawn as a row of chevrons (›››) pointing from a to b, between the trims: each chevron
// is three points (one arm, the tip, the other arm), `spacing` apart along the line from the
// shared anchor a. Reverse mirrors each arrow in its slot. Returns how many chevrons were written (3 points each).
fn int chevrons(Point a, Point b, float trim_a, float trim_b, float spacing, float size, Point[] out, bool reverse = false)
{
	Point from;
	Point to;
	if (spacing <= 0 || !trim(a, b, trim_a, trim_b, &from, &to)) return 0;
	float dx = to.x - from.x;
	float dy = to.y - from.y;
	float length = math::sqrt(dx * dx + dy * dy);
	if (length <= 0) return 0;
	float ux = dx / length;
	float uy = dy / length;
	// Include the last partially visible slot. The renderer clips its filled arms.
	int count = (int)(length / spacing);
	if ((float)count * spacing < length) count++;
	// Both directions grow from the same end, even when the players cross.
	float start = reverse ? 0 : size;
	float depth = reverse ? -size : size;
	int n;
	for (int k = 0; k < count && (usz)(n + 3) <= out.len; k++)
	{
		float d = start + (float)k * spacing;
		Point tip = { from.x + ux * d, from.y + uy * d };
		float bx = tip.x - ux * depth;
		float by = tip.y - uy * depth;
		out[n++] = { bx - uy * size * 0.8f, by + ux * size * 0.8f };
		out[n++] = tip;
		out[n++] = { bx + uy * size * 0.8f, by - ux * size * 0.8f };
	}
	return n / 3;
}

// Clip one convex arm at the route end. Clipping the two arms separately lets
// a partial chevron split into two pieces without bridging the empty centre.
fn int clip_arm(Point[4] arm, Point end, Point axis, Point[5]* out)
{
	int n;
	Point prev = arm[3];
	float before = (prev.x - end.x) * axis.x + (prev.y - end.y) * axis.y;
	foreach (p : arm)
	{
		float after = (p.x - end.x) * axis.x + (p.y - end.y) * axis.y;
		if ((before < 0 && after > 0) || (before > 0 && after < 0))
		{
			float t = before / (before - after);
			(*out)[n++] = { prev.x + t * (p.x - prev.x), prev.y + t * (p.y - prev.y) };
		}
		if (after <= 0) (*out)[n++] = p;
		prev = p;
		before = after;
	}
	return n;
}

// Offsets a segment sideways so the two directions of one link do not overlap.
fn void offset_pair(Point* a, Point* b, float by)
{
	float dx = b.x - a.x;
	float dy = b.y - a.y;
	float length = math::sqrt(dx * dx + dy * dy);
	if (length <= 0) return;
	float nx = -dy / length * by;
	float ny = dx / length * by;
	a.x += nx;
	a.y += ny;
	b.x += nx;
	b.y += ny;
}

// Interest layout: where node `node` sits in a square of side `size`. In spatial mode each cell
// is a tile and the node sits in its publication cell, spread around the tile's centre with the
// other publishers there; otherwise nodes sit on a ring around the single group's hub.
fn Point interest_position(Snapshot* snap, int node, float size)
{
	Node* n = &snap.nodes[node];
	ulong group = n.publication;
	if (group >= shared::CELL_GROUP_BASE && group < shared::CELL_GROUP_BASE + shared::CELLS)
	{
		int cell = (int)(group - shared::CELL_GROUP_BASE);
		float tile = size / shared::CELLS_PER_SIDE;
		float cx = ((float)(cell % shared::CELLS_PER_SIDE) + 0.5f) * tile;
		// A little below the tile's middle, clear of the tile's own label.
		float cy = ((float)(cell / shared::CELLS_PER_SIDE) + 0.58f) * tile;
		int count;
		int index;
		for (int i = 0; i < snap.node_count; i++)
		{
			if (snap.nodes[i].publication != group) continue;
			if (i == node) index = count;
			count++;
		}
		return count == 1 ? (Point){ cx, cy } : ring(count, index, cx, cy, tile * 0.24f);
	}
	return ring(snap.node_count, node, size / 2, size / 2, size * 0.36f);
}

fn bool is_spatial(Snapshot* snap)
{
	for (int i = 0; i < snap.node_count; i++)
	{
		ulong g = snap.nodes[i].publication;
		if (g >= shared::CELL_GROUP_BASE && g < shared::CELL_GROUP_BASE + shared::CELLS) return true;
	}
	return false;
}

// ---- Window layout ----------------------------------------------------------------------------

// Breakpoints. Wide: header in one row, side panel on the right. Medium: header in two rows
// (title and tabs, then the status chips), panel still on the right. Narrow (the preset's server
// column, phones-sized windows): everything stacks in one scrolling column, panel under the canvas.
const float WIDE = 1240;
const float NARROW = 860;

struct Layout
{
	bool narrow;
	bool compact;
	bool one_row_header;
	float header;
	float canvas;
}

fn Layout layout_for(float width, float height, bool network, float one_row_header, float panel_width)
{
	Layout l;
	l.narrow = width < NARROW;
	l.one_row_header = width >= WIDE;
	l.compact = width < 520;
	l.header = l.one_row_header ? one_row_header : (l.compact ? 124 : 92);
	float toolbar = network ? 40 : 0;   // the topology tabs
	float legend = width < 620 ? 44 : 28;
	float panel = l.narrow ? 0 : panel_width;
	float across = width - panel - 24;
	float down = height - l.header - toolbar - legend - 24;
	// Stacked: the canvas fills the width and the panel scrolls below it, so height only caps it
	// loosely; side by side it must fit both ways.
	l.canvas = l.narrow ? math::min(across, math::max(down, across * 0.75f)) : math::min(across, down);
	l.canvas = math::max(l.canvas, 160.0f);
	return l;
}

