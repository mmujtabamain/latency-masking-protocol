module lmp_test_discovery;

import lmp;
import std::core::mem;
import std::io;

// Deterministic discovery world: the in-memory network carries every message, and physical peer
// connections are emulated the way the ENet adapter reports them (dial, connect events on both
// sides with the advertised endpoint, hangups, losses).

const int N = 8;
const ulong STREAM = 1;
const ulong EVENTS = 2;

struct Seen
{
	int previews;
	int matched;
	int delivered;
	long lead;
}

fn void record(void* context, lmp::Event* e)
{
	Seen* seen = (Seen*)context;
	if (e.stream != EVENTS) return;
	if (e.type == EventType.PREVIEW) seen.previews++;
	if (e.type == EventType.DELIVER)
	{
		seen.delivered++;
		if (e.matched)
		{
			seen.matched++;
			seen.lead = e.lead;
		}
	}
}
const uint IP = 0x7F000001;

struct World
{
	SimNet* net;
	ServerCore server;
	ClientCore[N + 1] clients;
	bool[N + 1] connected;
	bool[N + 1][N + 1] linked;
	Seen[N + 1] seen;
}

fn ushort port_of(int endpoint) => (ushort)(40000 + endpoint);

fn void World.init(&self, ulong seed)
{
	*self = {};
	self.net = mem::new(SimNet);
	self.net.init(seed);
	self.server.init(lmp::default_config(), seed, {});
	ulong[4] groups = { 1, 2, 3, 4 };
	assert(self.server.register_stream(STREAM, Policy.COVERED, groups[..], 16));
	ulong[1] events = { 5 };
	assert(self.server.register_stream(EVENTS, Policy.SPECULATIVE, events[..], 64));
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
	self.seen[index] = {};
	c.init(config, lmp::MODE_PEERS, port_of(index), { .context = &self.seen[index], .on_event = &record });
	c.discovery.enable(selection, (ulong)index * 7919);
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
			while (Dial* d = c.discovery.next_dial())
			{
				int j = endpoint_of_port(d.port);
				if (j < 1 || j > N || !self.connected[j] || self.linked[i][j])
				{
					c.discovery.dialed(c, d, -1, self.net.now);
					continue;
				}
				c.discovery.dialed(c, d, j, self.net.now);
				self.linked[i][j] = true;
				self.linked[j][i] = true;
				if (!self.clients[j].discovery.on_peer_connected(&self.clients[j], i, lmp::PEER_VERSION, IP, port_of(i), self.net.now))
				{
					self.linked[i][j] = false;
					self.linked[j][i] = false;
					c.peer_lost(j);
					continue;
				}
				(void)c.discovery.on_peer_connected(c, j, 0, IP, port_of(j), self.net.now);
				more = true;
			}
			while (true)
			{
				int conn = c.discovery.next_hangup();
				if (conn <= 0) break;
				if (!self.linked[i][conn]) continue;
				self.linked[i][conn] = false;
				self.linked[conn][i] = false;
				c.peer_lost(conn);
				if (self.connected[conn]) self.clients[conn].peer_lost(i);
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
				self.clients[p.to].on_receive(p.from == 0 ? lmp::UPSTREAM : p.from, p.channel, p.bytes[:p.length], self.net.now);
			}
			self.flush();
		}
		self.net.now = next;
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
	ulong[1] one = { 1 };
	ulong[1] two = { 2 };
	ulong[1] three = { 3 };
	ulong[] none = {};
	w.join(1, lmp::default_config(), Selection.RANDOM, one[..], none);   // A publishes 1
	w.join(2, lmp::default_config(), Selection.RANDOM, none, one[..]);   // B subscribes 1
	w.join(3, lmp::default_config(), Selection.RANDOM, two[..], two[..]);    // C alone in 2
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
	ulong[1] g = { 1 };
	ulong[] none = {};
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
	assert(w.server.grant_count(w.server.slot_of_conn(1), true) == 1);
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
	assert(!c.discovery.on_peer_connected(c, 7, lmp::VERSION, IP, 50000, w.net.now));
	// Peer connect data without an introduction is held, then dropped after the hello timeout.
	assert(c.discovery.on_peer_connected(c, 7, lmp::PEER_VERSION, IP, 50000, w.net.now));
	w.linked[1][7] = true;
	char[lmp::PACKET_CEILING] bytes;
	Msg probe = lmp::msg(MsgType.PROBE, 1, 2, 3);
	int n = lmp::encode(&probe, bytes[..]);
	c.on_receive(7, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(c.outbox.count == 0, "replied to a probe before the hello");
	w.run(5 * lmp::SEC);
	assert(c.discovery.link_by_conn(7) == null);
}

fn void sampling_is_bounded_seeded_and_underfills_gracefully() @test
{
	Index index;
	index.init();
	defer index.free();
	// Publisher 0 in groups 1 and 2; group 1 has 3 subscribers, group 2 is empty.
	assert(index.add(0, 1, lmp::ROLE_PUBLISH) && index.add(0, 2, lmp::ROLE_PUBLISH));
	for (int s = 1; s <= 3; s++) assert(index.add(s, 1, lmp::ROLE_SUBSCRIBE));
	Rng a = { 5 };
	Rng b = { 5 };
	int[8] out_a;
	int[8] out_b;
	ulong[8] groups;
	SampleStats stats;
	int[] none = {};
	int n = lmp::sample(&index, &a, 0, 8, 8, none, null, null, out_a[..], groups[..], &stats);
	int m = lmp::sample(&index, &b, 0, 8, 8, none, null, null, out_b[..], groups[..], null);
	assert(n == m && n <= 3 && stats.draws <= 32);
	for (int i = 0; i < n; i++) assert(out_a[i] == out_b[i] && out_a[i] != 0);
	// Self-only and empty groups return nothing.
	Index lonely;
	lonely.init();
	defer lonely.free();
	assert(lonely.add(0, 9, lmp::ROLE_PUBLISH) && lonely.add(0, 9, lmp::ROLE_SUBSCRIBE));
	stats = {};
	assert(lmp::sample(&lonely, &a, 0, 4, 8, none, null, null, out_a[..], groups[..], &stats) == 0);
	assert(stats.draws == 16);
	// Exclusions are honoured.
	int[2] exclude = { 1, 2 };
	n = lmp::sample(&index, &a, 0, 4, 8, exclude[..], null, null, out_a[..], groups[..], null);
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
	ClientCore* a = &w.clients[1];
	char[3] payload = { 1, 2, 3 };
	OpId id;
	assert(a.publish(EVENTS, payload[..], &id) == Status.OK);
	assert(a.outbox.count == 2);
	Out* first = a.outbox.pop();
	Msg m;
	assert(first.conn == lmp::UPSTREAM && lmp::decode(first.bytes[:first.length], first.channel, &m) && m.type == MsgType.SUBMIT);
	w.net.send(1, 0, first.channel, first.bytes[:first.length]);
	Out* second = a.outbox.pop();
	assert(second.conn == 2 && lmp::decode(second.bytes[:second.length], second.channel, &m) && m.type == MsgType.PREVIEW);
	w.net.send(1, 2, second.channel, second.bytes[:second.length]);
	w.run(w.net.now + lmp::SEC);
	Seen* b = &w.seen[2];
	assert(b.previews == 1 && b.delivered == 1 && b.matched == 1);
	assert(b.lead > 60 * lmp::MS, "lead %d us", b.lead);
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
	Msg filler = lmp::msg(MsgType.RENEW);
	while (a.outbox.space() > 0) assert(a.outbox.push(lmp::UPSTREAM, &filler));
	char[1] payload = { 9 };
	OpId id;
	assert(a.publish(EVENTS, payload[..], &id) == Status.BACKPRESSURE);
	while (Out* o = a.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m) && m.type == MsgType.RENEW);
	}
}
