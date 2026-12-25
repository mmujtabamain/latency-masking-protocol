module lmp_test_discovery;

import lmp;
import lmp_full;
import std::core::mem;
import std::io;

// Deterministic discovery world: the in-memory network carries every message, and physical peer
// connections are emulated the way the ENet adapter reports them (dial, connect events on both
// sides with the advertised endpoint, hangups, losses).

const int N          = 8;
const ulong STREAM   = 1;
const ulong EVENTS   = 2;
const ulong EVENTS_B = 3;

struct Seen
{
	int previews;
	int verdicts;
	int verdicts_b;
	int coverage;
	int coverage_b;
}

fn void record(void* context, lmp::Event* e)
{
	Seen* seen = (Seen*)context;
	if (e.stream == EVENTS_B)
	{
		if (e.type == EventType.VERDICT) seen.verdicts_b++;
		if (e.type == EventType.COVERAGE) seen.coverage_b++;
		return;
	}
	if (e.stream != EVENTS) return;
	if (e.type == EventType.PREVIEW) seen.previews++;
	if (e.type == EventType.VERDICT) seen.verdicts++;
	if (e.type == EventType.COVERAGE) seen.coverage++;
}
const uint IP = 0x7F000001;

struct World
{
	SimNet* net;
	ServerCore server;
	ServerDiscovery server_full;
	ClientCore[N + 1] clients;
	Discovery[N + 1] full;
	bool[N + 1] connected;
	bool[N + 1][N + 1] linked;
	Seen[N + 1] seen;
	bool[N + 1] publishing;
	long next_publish;
	long next_timing;
}

fn ushort port_of(int endpoint) => (ushort)(40000 + endpoint);

fn void world_on_submit(void* context, int slot, ulong session, ulong stream, ulong sequence, char[] payload)
{
	World* w        = (World*)context;
	char[32] digest = lmp::element_digest(payload[..]);
	assert(w.server.verdict(slot, stream, sequence, true, digest[..]) == Status.OK);
	assert(w.server.coverage(slot, stream, sequence) == Status.OK);
}

fn void World.init(&self, ulong seed)
{
	*self = { };
	self.net = mem::new(SimNet);
	self.net.init(seed);
	self.server.init(lmp::default_config(), seed, { .context = self, .submit = &world_on_submit });
	self.server_full.init(&self.server);
	ulong[4] groups = { 1, 2, 3, 4 };
	assert(self.server.register_stream(STREAM, groups[..], 16));
	ulong[1] events = { 5 };
	assert(self.server.register_stream(EVENTS, events[..], 64));
	ulong[1] other = { 6 };
	assert(self.server.register_stream(EVENTS_B, other[..], 64));
}

fn void World.free(&self)
{
	for (int i = 1; i <= N; i++) if (self.connected[i]) self.clients[i].free();
	self.server.free();
	self.net.free();
	mem::free(self.net);
}

fn void World.join(&self, int index, Config config, Selection selection, ulong[] publish, ulong[] subscribe)
{
	ClientCore* c = &self.clients[index];
	self.seen[index] = { };
	c.init(config, lmp::MODE_PEERS, port_of(index), { .context = &self.seen[index], .on_event = &record });
	self.full[index].attach(c, selection, (ulong)index * 7919);
	self.connected[index] = true;
	assert(self.server.on_connect(index, index, IP, (ushort)(30000 + index)) != 0);
	c.start();
	foreach (g : publish) c.subscribe(g, lmp::ROLE_PUBLISH);
	foreach (g : subscribe) c.subscribe(g, lmp::ROLE_SUBSCRIBE);
}

fn void World.leave(&self, int index)
{
	for (int j = 1; j <= N; j++)
	{
		if (!self.linked[index][j]) continue;
		self.linked[index][j] = false;
		self.linked[j][index] = false;
		self.clients[j].peer_lost(index);
	}
	self.server.on_disconnect(index, self.net.now);
	self.clients[index].free();
	self.connected[index] = false;
}

fn int endpoint_of_port(ushort port) => (int)port - 40000;

fn void World.flush(&self)
{
	bool more = true;
	while (more)
	{
		more = false;
		while (Out* o = self.server.outbox.pop()) self.net.send(0, o.conn, o.channel, o.bytes[:o.length]);
		for (int i = 1; i <= N; i++)
		{
			if (!self.connected[i]) continue;
			ClientCore* c = &self.clients[i];
			while (Out* o = c.outbox.pop())
			{
				int to = o.conn == lmp::UPSTREAM ? 0 : o.conn;
				if (to && !self.linked[i][to]) continue;
				self.net.send(i, to, o.channel, o.bytes[:o.length]);
			}
			while (Dial* d = c.next_dial())
			{
				int j = endpoint_of_port(d.port);
				if (j < 1 || j > N || !self.connected[j] || self.linked[i][j])
				{
					c.dialed(d, -1, self.net.now);
					continue;
				}
				c.dialed(d, j, self.net.now);
				self.linked[i][j] = true;
				self.linked[j][i] = true;
				if (!self.clients[j].on_peer_connected(i, lmp::PEER_VERSION, IP, port_of(i), self.net.now))
				{
					self.linked[i][j] = false;
					self.linked[j][i] = false;
					c.peer_lost(j);
					continue;
				}
				(void)c.on_peer_connected(j, 0, IP, port_of(j), self.net.now);
				more = true;
			}
			while (true)
			{
				int conn = c.next_hangup();
				if (conn <= 0) break;
				if (!self.linked[i][conn]) continue;
				self.linked[i][conn] = false;
				self.linked[conn][i] = false;
				c.peer_lost(conn);
				// The other side sees a deliberate close, as ENet reports it with data 1.
				if (self.connected[conn]) self.clients[conn].peer_lost(i, true);
				more = true;
			}
			if (c.outbox.count) more = true;
		}
		if (self.server.outbox.count) more = true;
	}
}

fn void World.run(&self, long until)
{
	long step = 10 * lmp::MS;
	while (self.net.now < until)
	{
		long next = self.net.now + step;
		self.flush();
		SimPacket p;
		while (self.net.next(next, &p))
		{
			if (p.to == 0)
			{
				self.server.on_receive(p.from, p.channel, p.bytes[:p.length], self.net.now);
			}
			else if (self.connected[p.to] && (p.from == 0 || self.linked[p.to][p.from]))
			{
				self.clients[p.to].on_receive(
					p.from == 0 ? lmp::UPSTREAM : p.from,
					p.channel,
					p.bytes[:p.length],
					self.net.now
				);
			}
			self.flush();
		}
		self.net.now = next;
		// Adapter duties: report measured server RTTs, advertise server timing and publish.
		if (next >= self.next_timing)
		{
			self.next_timing = next + lmp::SEC;
			self.server.server_wait = 5 * lmp::MS;
			self.server.advertise_timing(EVENTS);
			for (int i = 1; i <= N; i++)
			{
				if (!self.connected[i]) continue;
				self.clients[i].set_server_rtt(self.net.links[i][0].delay + self.net.links[0][i].delay, next);
			}
		}
		if (next >= self.next_publish)
		{
			self.next_publish = next + 50 * lmp::MS;
			for (int i = 1; i <= N; i++)
			{
				if (!self.connected[i] || !self.publishing[i]) continue;
				char[2] payload = { (char)i, (char)(next / lmp::MS) };
				ulong sequence;
				(void)self.clients[i].publish(EVENTS, payload[..], next, &sequence);
			}
		}
		self.server.service(next);
		for (int i = 1; i <= N; i++) if (self.connected[i]) self.clients[i].service(next);
		self.flush();
	}
}

fn bool World.route(&self, int from, int to, ulong group = 0)
{
	ClientCore* a = &self.clients[from];
	ulong partner = self.clients[to].session;
	foreach (&g : a.grants)
	{
		if (g.used && g.publisher == a.session && g.subscriber == partner && (!group || g.group == group)) return true;
	}
	return false;
}

fn int World.outgoing(&self, int index) => self.clients[index].direction_count(true);
fn int World.incoming(&self, int index) => self.clients[index].direction_count(false);

fn int World.links(&self, int index)
{
	int n;
	for (int j = 1; j <= N; j++) if (self.linked[index][j]) n++;
	return n;
}

fn void World.uniform(&self, int count, LinkProfile profile)
{
	for (int a = 0; a <= count; a++) for (int b = 0; b <= count; b++) if (a != b) self.net.set(a, b, profile);
}

fn void three_mutual_publishers_connect_pairwise_over_one_link_each() @test
{
	World* w = mem::new(World);
	w.init(11);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.uniform(3, { .delay = 5 * lmp::MS });
	ulong[1] g = { 1 };
	for (int i = 1; i <= 3; i++) w.join(i, lmp::default_config(), Selection.RANDOM, g[..], g[..]);
	w.run(8 * lmp::SEC);
	for (int i = 1; i <= 3; i++)
	{
		for (int j = 1; j <= 3; j++)
		{
			if (i == j) continue;
			assert(w.route(i, j), "missing route %d -> %d", i, j);
		}
		// Both directions with each partner share one physical connection.
		assert(w.links(i) == 2, "client %d has %d links", i, w.links(i));
	}
}

// A -> B only; C disjoint; D <-> E mutual on one connection.
fn void routes_follow_directional_interests() @test
{
	World* w = mem::new(World);
	w.init(12);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.uniform(5, { .delay = 5 * lmp::MS });
	ulong[1] one   = { 1 };
	ulong[1] two   = { 2 };
	ulong[1] three = { 3 };
	ulong[] none   = { };
	w.join(1, lmp::default_config(), Selection.RANDOM, one[..], none); // A publishes 1
	w.join(2, lmp::default_config(), Selection.RANDOM, none, one[..]); // B subscribes 1
	w.join(3, lmp::default_config(), Selection.RANDOM, two[..], two[..]); // C alone in 2
	w.join(4, lmp::default_config(), Selection.RANDOM, three[..], three[..]); // D in 3
	w.join(5, lmp::default_config(), Selection.RANDOM, three[..], three[..]); // E in 3
	w.run(8 * lmp::SEC);
	assert(w.route(1, 2, 1));
	assert(!w.route(2, 1));
	assert(w.outgoing(3) == 0 && w.incoming(3) == 0 && w.links(3) == 0);
	assert(w.route(4, 5) && w.route(5, 4));
	assert(w.links(4) == 1 && w.links(5) == 1);
	assert(!w.route(1, 3) && !w.route(1, 4));
}

fn void caps_bound_routes_at_both_endpoints() @test
{
	World* w = mem::new(World);
	w.init(13);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.uniform(6, { .delay = 5 * lmp::MS });
	Config tight = lmp::default_config();
	tight.outgoing_cap = 1;
	tight.incoming_cap = 1;
	tight.physical_cap = 2;
	tight.candidate_cap = 2;
	ulong[1] g   = { 1 };
	ulong[] none = { };
	// One publisher with a budget of one, five subscribers.
	w.join(1, tight, Selection.RANDOM, g[..], none);
	for (int i = 2; i <= 6; i++) w.join(i, tight, Selection.RANDOM, none, g[..]);
	w.run(10 * lmp::SEC);
	assert(w.outgoing(1) == 1, "publisher has %d routes", w.outgoing(1));
	for (int i = 2; i <= 6; i++) assert(w.incoming(i) <= 1);
	assert(w.links(1) <= tight.physical_cap + tight.probe_budget);
}

fn void a_departed_peer_releases_its_routes_and_the_server_session_continues() @test
{
	World* w = mem::new(World);
	w.init(14);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.uniform(3, { .delay = 5 * lmp::MS });
	ulong[1] g = { 1 };
	for (int i = 1; i <= 3; i++) w.join(i, lmp::default_config(), Selection.RANDOM, g[..], g[..]);
	w.run(6 * lmp::SEC);
	assert(w.route(1, 2));
	w.leave(2);
	w.run(8 * lmp::SEC);
	assert(!w.route(1, 2) && w.links(1) == 1);
	assert(w.route(1, 3) && w.route(3, 1));
	assert(w.server_full.grant_count(&w.server, w.server.slot_of_conn(1), true) == 1);
}

fn void unknown_inbound_connections_without_hello_are_dropped() @test
{
	World* w = mem::new(World);
	w.init(15);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.uniform(2, { .delay = 5 * lmp::MS });
	ulong[1] g = { 1 };
	w.join(1, lmp::default_config(), Selection.RANDOM, g[..], g[..]);
	w.run(lmp::SEC);
	ClientCore* c = &w.clients[1];
	// Server-protocol connect data on the peer host is refused outright.
	assert(!c.on_peer_connected(7, lmp::VERSION, IP, 50000, w.net.now));
	// Peer connect data without an introduction is held, then dropped after the hello timeout.
	assert(c.on_peer_connected(7, lmp::PEER_VERSION, IP, 50000, w.net.now));
	w.linked[1][7] = true;
	char[lmp::PACKET_CEILING] bytes;
	Msg probe = lmp::msg(MsgType.PROBE, 1, 2, 3);
	int n     = lmp::encode(&probe, bytes[..]);
	c.on_receive(7, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(c.outbox.count == 0, "replied to a probe before the hello");
	w.run(5 * lmp::SEC);
	assert(c.link_by_conn(7) == null);
}

fn void sampling_is_bounded_seeded_and_underfills_gracefully() @test
{
	Index index;
	index.init();
	defer index.free();
	// Publisher 0 in groups 1 and 2; group 1 has 3 subscribers, group 2 is empty.
	assert(index.add(0, 1, lmp::ROLE_PUBLISH) && index.add(0, 2, lmp::ROLE_PUBLISH));
	for (int s = 1; s <= 3; s++) assert(index.add(s, 1, lmp::ROLE_SUBSCRIBE));
	Rng a      = { 5 };
	Rng b      = { 5 };
	int[8] out_a;
	int[8] out_b;
	ulong[8] groups;
	lmp_full::SampleStats stats;
	int[] none = { };
	int n      = lmp_full::sample(&index, &a, 0, 8, 8, none, null, null, out_a[..], groups[..], &stats);
	int m      = lmp_full::sample(&index, &b, 0, 8, 8, none, null, null, out_b[..], groups[..], null);
	assert(n == m && n <= 3 && stats.draws <= 32);
	for (int i = 0; i < n; i++) assert(out_a[i] == out_b[i] && out_a[i] != 0);
	// Self-only and empty groups return nothing.
	Index lonely;
	lonely.init();
	defer lonely.free();
	assert(lonely.add(0, 9, lmp::ROLE_PUBLISH) && lonely.add(0, 9, lmp::ROLE_SUBSCRIBE));
	stats = { };
	assert(lmp_full::sample(&lonely, &a, 0, 4, 8, none, null, null, out_a[..], groups[..], &stats) == 0);
	assert(stats.draws == 16);
	// Exclusions are honoured.
	int[2] exclude = { 1, 2 };
	n = lmp_full::sample(&index, &a, 0, 4, 8, exclude[..], null, null, out_a[..], groups[..], null);
	for (int i = 0; i < n; i++) assert(out_a[i] == 3);
}

// Upstream-first: the authoritative submission enters the queue before any direct copy, and a
// direct preview reaches the subscriber well before the server's decision over slow server paths.
fn void direct_previews_follow_the_upstream_submission_and_lead_the_decision() @test
{
	World* w = mem::new(World);
	w.init(16);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.uniform(2, { .delay = 40 * lmp::MS });
	w.net.set(1, 2, { .delay = 2 * lmp::MS });
	w.net.set(2, 1, { .delay = 2 * lmp::MS });
	ulong[1] g = { 5 };
	for (int i = 1; i <= 2; i++) w.join(i, lmp::default_config(), Selection.RANDOM, g[..], g[..]);
	w.run(8 * lmp::SEC);
	assert(w.route(1, 2, 5));
	w.flush();
	ClientCore* a   = &w.clients[1];
	char[3] payload = { 1, 2, 3 };
	ulong sequence;
	assert(a.publish(EVENTS, payload[..], w.net.now, &sequence) == Status.OK && sequence == 1);
	assert(a.outbox.count == 2);
	Out* first = a.outbox.pop();
	Msg m;
	assert(first.conn == lmp::UPSTREAM && lmp::decode(
		first.bytes[:first.length],
		first.channel,
		&m
	) && m.type == MsgType.SUBMIT);
	assert(m.f[0] == EVENTS && m.f[1] == 1 && m.payload.len == 3);
	w.net.send(1, 0, first.channel, first.bytes[:first.length]);
	Out* second = a.outbox.pop();
	assert(second.conn == 2 && lmp::decode(
		second.bytes[:second.length],
		second.channel,
		&m
	) && m.type == MsgType.PREVIEW);
	assert(m.f[2] == EVENTS && m.f[3] == 1 && m.payload.len == 3);
	w.net.send(1, 2, second.channel, second.bytes[:second.length]);
	w.run(w.net.now + lmp::SEC);
	Seen* b = &w.seen[2];
	assert(b.previews == 1 && b.verdicts == 1 && b.coverage == 1);
	ElementPublisher* p = w.clients[2].stream(EVENTS).rx.publisher(w.clients[1].session, false);
	assert(p && p.useful == 1 && p.lead_sum > 60 * lmp::MS, "lead %d us", p ? p.lead_sum : 0);
}

// If the submission cannot be queued, the publication fails and no preview leaves.
fn void a_full_upstream_queue_fails_the_publication_without_previews() @test
{
	World* w = mem::new(World);
	w.init(17);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.uniform(2, { .delay = 5 * lmp::MS });
	ulong[1] g = { 5 };
	for (int i = 1; i <= 2; i++) w.join(i, lmp::default_config(), Selection.RANDOM, g[..], g[..]);
	w.run(6 * lmp::SEC);
	assert(w.route(1, 2, 5));
	w.flush();
	ClientCore* a = &w.clients[1];
	Msg filler    = lmp::msg(MsgType.RENEW);
	while (a.outbox.space() > 0) assert(a.outbox.push(lmp::UPSTREAM, &filler));
	char[1] payload = { 9 };
	ulong sequence;
	assert(a.publish(EVENTS, payload[..], w.net.now, &sequence) == Status.BACKPRESSURE);
	while (Out* o = a.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m) && m.type == MsgType.RENEW);
	}
}

fn World* adaptive_world(ulong seed, long server_leg, long direct)
{
	World* w = mem::new(World);
	w.init(seed);
	w.uniform(N, { .delay = server_leg });
	for (int a = 1; a <= N; a++) for (int b = 1; b <= N; b++) if (a != b) w.net.set(a, b, { .delay = direct });
	return w;
}

fn void destroy(World* w)
{
	w.free();
	mem::free(w);
}

// 10 ms per server leg, 150 ms direct: the direct path is never worth a route.
fn void adaptive_selection_never_admits_a_slower_direct_path() @test
{
	World* w = adaptive_world(21, 10 * lmp::MS, 150 * lmp::MS);
	defer destroy(w);
	ulong[1] g = { 5 };
	for (int i = 1; i <= 2; i++)
	{
		w.join(i, lmp::default_config(), Selection.ADAPTIVE, g[..], g[..]);
		w.publishing[i] = true;
	}
	w.run(12 * lmp::SEC);
	assert(!w.route(1, 2) && !w.route(2, 1));
	assert(w.full[1].metrics.probe_successes > 0, "the candidate was never measured");
}

fn void adaptive_selection_admits_a_clearly_faster_direct_path() @test
{
	World* w = adaptive_world(22, 60 * lmp::MS, 3 * lmp::MS);
	defer destroy(w);
	ulong[1] g = { 5 };
	for (int i = 1; i <= 2; i++)
	{
		w.join(i, lmp::default_config(), Selection.ADAPTIVE, g[..], g[..]);
		w.publishing[i] = true;
	}
	w.run(8 * lmp::SEC);
	assert(w.route(1, 2) && w.route(2, 1));
	// Receivers report useful leads, so the route is measured rather than estimated.
	w.run(14 * lmp::SEC);
	Candidate* c = w.full[1].candidate(w.clients[2].session);
	assert(c && c.measured() && c.useful > 0.9 && c.lead > 80 * lmp::MS, "Q %f L %f", c.useful, c.lead);
}

// A route whose direct path turns slow is demoted after two low evaluations, not at once.
fn void a_route_that_stops_helping_is_demoted_with_hysteresis() @test
{
	World* w = adaptive_world(23, 60 * lmp::MS, 3 * lmp::MS);
	defer destroy(w);
	ulong[1] g = { 5 };
	for (int i = 1; i <= 2; i++)
	{
		w.join(i, lmp::default_config(), Selection.ADAPTIVE, g[..], g[..]);
		w.publishing[i] = true;
	}
	w.run(10 * lmp::SEC);
	assert(w.route(1, 2));
	w.net.set(1, 2, { .delay = 300 * lmp::MS });
	w.net.set(2, 1, { .delay = 300 * lmp::MS });
	w.run(w.net.now + 2 * lmp::SEC + 500 * lmp::MS);
	assert(w.route(1, 2), "demoted after a single evaluation");
	w.run(w.net.now + 6 * lmp::SEC);
	assert(!w.route(1, 2));
	assert(w.full[1].metrics.demotions >= 1);
	// Previews over the demoted route stop; verdicts and coverage continue through the server.
	int before = w.seen[2].verdicts;
	w.run(w.net.now + 2 * lmp::SEC);
	assert(w.seen[2].verdicts > before);
}

// With one outgoing slot, a clearly better challenger replaces the incumbent after its tenure.
fn void a_better_candidate_replaces_the_weakest_route_after_tenure() @test
{
	World* w = adaptive_world(24, 60 * lmp::MS, 40 * lmp::MS);
	defer destroy(w);
	w.net.set(1, 3, { .delay = 2 * lmp::MS });
	w.net.set(3, 1, { .delay = 2 * lmp::MS });
	Config one = lmp::default_config();
	one.outgoing_cap = 1;
	one.physical_cap = 5;
	ulong[1] g   = { 5 };
	ulong[] none = { };
	w.join(1, one, Selection.ADAPTIVE, g[..], none);
	w.publishing[1] = true;
	w.join(2, lmp::default_config(), Selection.ADAPTIVE, none, g[..]);
	w.run(8 * lmp::SEC);
	assert(w.route(1, 2));
	w.join(3, lmp::default_config(), Selection.ADAPTIVE, none, g[..]);
	w.run(w.net.now + 4 * lmp::SEC);
	// Minimum tenure protects the incumbent.
	assert(w.route(1, 2) && !w.route(1, 3));
	w.run(w.net.now + 30 * lmp::SEC);
	assert(w.route(1, 3) && !w.route(1, 2), "no replacement");
	assert(w.outgoing(1) == 1);
	assert(w.full[1].metrics.replacements >= 1);
}

// Spatial cell change: recipients still subscribed to the new group keep their route through a
// grant transfer on the same link, with no new probe or admission; the others lose it.
fn void a_publication_move_transfers_the_route_without_new_admission() @test
{
	World* w = adaptive_world(31, 30 * lmp::MS, 3 * lmp::MS);
	defer destroy(w);
	ulong[1] one     = { 1 };
	ulong[2] one_two = { 1, 2 };
	ulong[] none     = { };
	w.join(1, lmp::default_config(), Selection.RANDOM, one[..], none);
	w.join(2, lmp::default_config(), Selection.RANDOM, none, one_two[..]);
	w.run(6 * lmp::SEC);
	assert(w.route(1, 2, 1));
	DiscoveryMetrics before = w.full[1].metrics;
	int slot                = w.server.slot_of_conn(1);
	assert(w.server.move_publication(slot, STREAM, 1, 2, w.net.now) != 0);
	w.run(w.net.now + 500 * lmp::MS);
	assert(w.route(1, 2, 2) && !w.route(1, 2, 1));
	assert(w.clients[1].publication_group(STREAM) == 2);
	assert(w.clients[2].metrics.transfers == 1);
	DiscoveryMetrics after = w.full[1].metrics;
	assert(after.admissions == before.admissions
		&& after.introductions == before.introductions, "transfer needed a new round");
	assert(w.links(1) == 1);
	// Moving to a group the recipient does not subscribe to retires the route.
	assert(w.server.move_publication(slot, STREAM, 2, 3, w.net.now) != 0);
	w.run(w.net.now + 500 * lmp::MS);
	assert(!w.route(1, 2));
}

// Unsubscribing stops previews at once; a preview sent on the old grant can never be applied
// after resubscription, because the new subscription generation does not match it.
fn void no_stale_preview_survives_a_resubscription() @test
{
	World* w = adaptive_world(32, 40 * lmp::MS, 2 * lmp::MS);
	defer destroy(w);
	ulong[1] g = { 5 };
	w.join(1, lmp::default_config(), Selection.RANDOM, g[..], g[..]);
	w.join(2, lmp::default_config(), Selection.RANDOM, g[..], g[..]);
	w.run(8 * lmp::SEC);
	assert(w.route(1, 2, 5));
	ClientCore* a = &w.clients[1];
	ClientCore* b = &w.clients[2];
	ulong old_grant;
	foreach (&gr : a.grants) if (gr.used && gr.publisher == a.session && gr.subscriber == b.session) old_grant = gr.id;
	b.unsubscribe(5, lmp::ROLE_SUBSCRIBE);
	b.subscribe(5, lmp::ROLE_SUBSCRIBE);
	w.flush();
	int previews    = w.seen[2].previews;
	// In flight on the old grant while the server processes the resubscription.
	char[1] payload = { 1 };
	ulong sequence;
	assert(a.publish(EVENTS, payload[..], w.net.now, &sequence) == Status.OK);
	w.run(w.net.now + 30 * lmp::MS);
	assert(w.seen[2].previews == previews, "a preview was applied without a subscription");
	// After resubscription, a delayed preview carrying the old grant is refused.
	w.run(w.net.now + lmp::SEC);
	assert(b.subscription(5, lmp::ROLE_SUBSCRIBE) != null);
	previews = w.seen[2].previews;
	long refused = b.metrics.unauthorized_previews + b.metrics.stale_previews;
	Msg stale    = lmp::msg(MsgType.PREVIEW, old_grant, a.session, EVENTS, sequence + 100);
	stale.payload = payload[..];
	char[lmp::PACKET_CEILING] bytes;
	int n = lmp::encode(&stale, bytes[..]);
	b.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(w.seen[2].previews == previews, "a stale grant revived the old subscription");
	assert(b.metrics.unauthorized_previews + b.metrics.stale_previews == refused + 1);
	// Verdicts and coverage continue through the new subscription.
	assert(w.seen[2].verdicts >= 1);
}

// Non-spatial filtering in the generic fixture: verdicts and coverage reach only subscribers of
// the stream's group.
fn void verdict_and_coverage_delivery_is_filtered_by_subscription() @test
{
	World* w = adaptive_world(33, 10 * lmp::MS, 3 * lmp::MS);
	defer destroy(w);
	ulong[2] both = { 5, 6 };
	ulong[] none  = { };
	ulong[1] five = { 5 };
	ulong[1] six  = { 6 };
	w.join(1, lmp::default_config(), Selection.RANDOM, both[..], none);
	w.join(2, lmp::default_config(), Selection.RANDOM, none, five[..]);
	w.join(3, lmp::default_config(), Selection.RANDOM, none, six[..]);
	w.run(3 * lmp::SEC);
	char[1] payload = { 7 };
	ulong sequence;
	for (int i = 0; i < 5; i++)
	{
		assert(w.clients[1].publish(EVENTS, payload[..], w.net.now, &sequence) == Status.OK);
		assert(w.clients[1].publish(EVENTS_B, payload[..], w.net.now, &sequence) == Status.OK);
	}
	w.run(w.net.now + lmp::SEC);
	assert(w.seen[2].verdicts == 5 && w.seen[2].verdicts_b == 0);
	assert(w.seen[3].verdicts == 0 && w.seen[3].verdicts_b == 5);
	assert(w.seen[2].coverage == 5 && w.seen[2].coverage_b == 0);
	assert(w.seen[3].coverage == 0 && w.seen[3].coverage_b == 5);
	// Direct previews follow the same rule: no route exists between the two subscribers.
	assert(!w.route(2, 3) && !w.route(3, 2));
	assert(w.clients[2].metrics.unauthorized_previews == 0 && w.clients[3].metrics.unauthorized_previews == 0);
}