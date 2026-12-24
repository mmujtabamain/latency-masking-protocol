module lmp_test_direct;

import lmp;
import std::core::mem;

// Core-only direct-preview test driver: manual memberships, introductions and grants, with no
// full-discovery module linked into these tests' policy. It exercises the direct profile's
// operation stream, coverage, relay, pause and mode changes through the core's own protocol
// mechanics.

const int N = 4;
const uint IP = 0x7F000001;
const int MAX_WATCH = 96;

struct Watcher
{
	int count;
	EventType[MAX_WATCH] types;
	ulong[MAX_WATCH] streams;
	ulong[MAX_WATCH] sessions;
	ulong[MAX_WATCH] sequences;
	int[MAX_WATCH] outcomes;
	int[MAX_WATCH] payload_len;
}

fn void watch(void* context, Event* e)
{
	Watcher* w = (Watcher*)context;
	if (w.count < MAX_WATCH)
	{
		int i = w.count;
		w.types[i] = e.type;
		w.streams[i] = e.stream;
		w.sessions[i] = e.id.session;
		w.sequences[i] = e.id.sequence;
		w.outcomes[i] = (int)e.outcome.ordinal;
		w.payload_len[i] = (int)e.payload.len;
	}
	w.count++;
}

fn bool Watcher.has_type(&self, EventType type, ulong stream = 0)
{
	for (int i = 0; i < self.count && i < MAX_WATCH; i++)
	{
		if (self.types[i] == type && (!stream || self.streams[i] == stream)) return true;
	}
	return false;
}

fn int Watcher.count_type(&self, EventType type, ulong stream = 0)
{
	int n;
	for (int i = 0; i < self.count && i < MAX_WATCH; i++)
	{
		if (self.types[i] == type && (!stream || self.streams[i] == stream)) n++;
	}
	return n;
}

struct World
{
	SimNet* net;
	Config config;
	ServerCore server;
	ClientCore[N + 1] clients;
	Watcher[N + 1] watched;
	bool[N + 1] connected;
	bool[N + 1][N + 1] linked;
}

fn ushort port_of(int endpoint) => (ushort)(40000 + endpoint);

fn void World.init(&self, ulong seed)
{
	*self = {};
	self.config = lmp::default_config();
	self.config.direct_preview = true;
	self.net = mem::new(SimNet);
	self.net.init(seed);
	self.server.init(self.config, seed, {});
	ulong[] no_groups = {};
	assert(self.server.register_stream(lmp::MOVEMENT_STREAM, Policy.COVERED, no_groups, 381));
	assert(self.server.register_stream(lmp::OPERATION_STREAM, Policy.SPECULATIVE, no_groups, lmp::MAX_OPERATION));
}

fn void World.free(&self)
{
	for (int i = 1; i <= N; i++) if (self.connected[i]) self.clients[i].free();
	self.server.free();
	self.net.free();
	mem::free(self.net);
}

fn void World.join(&self, int index, char mode = lmp::MODE_PEERS | lmp::MODE_OPERATIONS)
{
	ClientCore* c = &self.clients[index];
	self.watched[index] = {};
	c.init(self.config, mode, port_of(index), { .context = &self.watched[index], .on_event = &watch });
	self.connected[index] = true;
	assert(self.server.on_connect(index, index, IP, (ushort)(30000 + index)) != 0);
	c.start();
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
				if (j < 1 || j > N || !self.connected[j] || self.linked[i][j]) continue;
				self.linked[i][j] = true;
				self.linked[j][i] = true;
				c.direct_peer_opened(j, d.pair, d.ipv4, d.port, self.net.now);
				// The acceptor does not know the introduction by source endpoint; the peer hello matches it.
				self.clients[j].direct_peer_opened(i, 0, IP, (ushort)59999, self.net.now);
				more = true;
			}
			while (true)
			{
				int conn = c.next_hangup();
				if (conn <= 0) break;
				if (!self.linked[i][conn]) continue;
				self.linked[i][conn] = false;
				self.linked[conn][i] = false;
				c.peer_lost(conn, true);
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

fn int World.interest(&self, int pub, int sub)
{
	int pub_slot = self.server.slot_of_conn(pub);
	int sub_slot = self.server.slot_of_conn(sub);
	self.server.direct_interest(pub_slot, sub_slot, true, self.net.now);
	return pub_slot;
}

// Runs the manual direct-preview policy: introduce the pair, measure it, then grant if ok.
fn bool World.connect_pair(&self, int pub, int sub)
{
	int pub_slot = self.server.slot_of_conn(pub);
	int sub_slot = self.server.slot_of_conn(sub);
	ulong group = self.server.session_id(pub_slot);
	self.server.direct_interest(pub_slot, sub_slot, true, self.net.now);
	self.server.introduce(pub_slot, sub_slot, group, self.net.now);
	self.run(self.net.now + 1200 * lmp::MS);
	bool ok;
	for (int i = 0; i < self.server.measurement_count; i++)
	{
		PairMeasurement pm = self.server.measurements[i];
		if ((pm.a == pub_slot && pm.b == sub_slot) || (pm.a == sub_slot && pm.b == pub_slot)) ok = pm.ok;
	}
	if (!ok) return false;
	if (!self.server.grant(pub_slot, sub_slot, group, self.net.now)) return false;
	self.run(self.net.now + 10 * lmp::MS);
	return true;
}

fn void interest_introduction_probe_and_grant_allow_direct_previews_and_coverage() @test
{
	World* w = mem::new(World);
	w.init(11);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1);
	w.join(2);
	w.run(100 * lmp::MS);
	assert(w.connect_pair(1, 2));
	w.run(w.net.now + 10 * lmp::MS);
	ClientCore* pub = &w.clients[1];
	ClientCore* sub = &w.clients[2];
	assert(pub.direction_count(true) == 1 && sub.direction_count(false) == 1);
	ulong group = pub.publication_group(lmp::MOVEMENT_STREAM);
	assert(group == pub.session);
	assert(sub.generation(group, lmp::ROLE_SUBSCRIBE) != 0);
	char[4] element = { 1, 2, 3, 4 };
	assert(pub.preview_covered(lmp::MOVEMENT_STREAM, group, 1, 4, element[..]) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	ClientCore* s = sub;
	CoveredRx* rx = s.stream(lmp::MOVEMENT_STREAM).covered;
	assert(rx != null);
	assert(rx.get(group, 1).len == 4);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM));
	w.server.direct_coverage(w.server.slot_of_conn(1), 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(rx.coverage(group) == 1);
	assert(rx.get(group, 1).len == 0);
	assert(s.metrics.coverage_received == 1);
	assert(w.watched[2].has_type(EventType.CHECKPOINT, lmp::MOVEMENT_STREAM));
}

fn void operation_flow() @test
{
	World* w = mem::new(World);
	w.init(13);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1);
	w.join(2);
	w.run(100 * lmp::MS);
	assert(w.connect_pair(1, 2));
	w.run(w.net.now + 10 * lmp::MS);
	ClientCore* pub = &w.clients[1];
	ClientCore* sub = &w.clients[2];
	int pub_slot = w.server.slot_of_conn(1);
	long now = w.net.now;
	char[1] punch = { 1 };
	ulong seq = pub.direct_submit(punch[..], now);
	assert(seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.pending() == 1 && sub.ops.shown == 1);
	assert(w.server.direct_open(pub_slot, 1) == 1);
	assert(w.server.direct_open(pub_slot, 2) == 0);
	w.server.direct_decide(pub_slot, 1, true);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.pending() == 1 && sub.ops.accepted == 1);
	assert(w.watched[2].has_type(EventType.DELIVER, lmp::OPERATION_STREAM));
	w.server.direct_complete(pub_slot, 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.pending() == 0 && sub.ops.completed_count == 1);
	assert(w.watched[2].has_type(EventType.CHECKPOINT, lmp::OPERATION_STREAM));
	// Repeated completion is a no-op.
	w.server.direct_complete(pub_slot, 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.completed_count == 1);
	// A second submit while the first is undecided rejects the passed-over operation.
	seq = pub.direct_submit(punch[..], now);
	assert(seq == 2);
	w.run(w.net.now + 10 * lmp::MS);
	seq = pub.direct_submit(punch[..], now);
	assert(seq == 3);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.rejected >= 1);
	assert(w.server.direct_open(pub_slot, 1) == 3);
	w.server.direct_decide(pub_slot, 3, false);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.rejected >= 2 && sub.ops.pending() == 0);
	// Expiry is once-only and a late decision changes nothing.
	seq = pub.direct_submit(punch[..], now);
	assert(seq == 4);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.pending() == 1);
	w.run(now + w.config.operation_expiry + 100_000);
	assert(sub.ops.pending() == 0 && sub.ops.expired >= 1);
	long accepted = sub.ops.accepted;
	w.server.direct_decide(pub_slot, 4, true);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.accepted == accepted);
}

fn void relay_and_pause_and_disconnect() @test
{
	World* w = mem::new(World);
	w.init(14);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1, lmp::MODE_PEERS | lmp::MODE_OPERATIONS);
	w.join(2, lmp::MODE_RELAY | lmp::MODE_OPERATIONS);
	w.run(100 * lmp::MS);
	int pub_slot = w.interest(1, 2);
	ulong group = w.server.session_id(pub_slot);
	// Relay mode subscriber gets relayed movement and operations without a route.
	char[4] element = { 7, 8, 9, 10 };
	w.server.relay(pub_slot, lmp::MOVEMENT_STREAM, 1, 4, element[..]);
	w.run(w.net.now + 10 * lmp::MS);
	ClientCore* sub = &w.clients[2];
	CoveredRx* rx = sub.stream(lmp::MOVEMENT_STREAM).covered;
	assert(sub.metrics.relayed_received == 1);
	assert(rx.get(group, 1).len == 4);
	char[1] punch = { 1 };
	ClientCore* pub = &w.clients[1];
	ulong seq = pub.direct_submit(punch[..], w.net.now);
	assert(seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.server.metrics.relayed >= 2, "operation relay did not go out");
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::OPERATION_STREAM));
	w.server.direct_decide(pub_slot, 1, true);
	w.server.direct_complete(pub_slot, 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.ops.pending() == 0 && sub.ops.completed_count == 1);
	w.server.direct_coverage(pub_slot, 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(rx.coverage(group) == 1);
	// Pause revokes routes and stops new grants/relay; resume allows grants again.
	w.server.direct_interest(pub_slot, w.server.slot_of_conn(2), true, w.net.now);
	w.server.paused = true;
	w.server.service(w.net.now);
	w.run(w.net.now + 10 * lmp::MS);
	assert(!w.clients[2].direction_count(false) && !w.clients[1].direction_count(true));
	assert(w.server.grant(pub_slot, w.server.slot_of_conn(2), group, w.net.now) == 0);
	w.server.paused = false;
	assert(w.server.grant(pub_slot, w.server.slot_of_conn(2), group, w.net.now) != 0);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.clients[2].direction_count(false) == 1);
	// Disconnect revokes the route and removes the player and membership.
	w.server.on_disconnect(1, w.net.now);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.clients[2].direction_count(false) == 0);
	assert(w.clients[2].player_of(pub.session) == 0);
	assert(w.clients[2].subscription(group, lmp::ROLE_SUBSCRIBE) == null);
}

fn void direct_clock_and_foreign_input_are_ignored() @test
{
	World* w = mem::new(World);
	w.init(15);
	defer
	{
		w.free();
		mem::free(w);
	}
	long invalid = w.server.metrics.invalid;
	w.join(1);
	// Connect a session that never says HELLO: nothing is sent to it and its records are invalid.
	assert(w.server.on_connect(9, 9, IP, 40009) != 0);
	w.server.direct_coverage(w.server.slot_of_conn(9), 3);
	Msg rtt = lmp::msg(MsgType.RTT_REPORT, 5);
	char[lmp::PACKET_CEILING] bytes;
	int n = lmp::encode(&rtt, bytes[..]);
	w.server.on_receive(9, lmp::CHANNEL_CONTROL, bytes[:n], w.net.now);
	assert(w.server.metrics.invalid == invalid + 1);
	assert(w.server.outbox.count == 0);
}
