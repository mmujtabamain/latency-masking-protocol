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
	int[MAX_WATCH] elements;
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
		w.elements[i] = e.element;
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

fn bool Watcher.has_element(&self, EventType type, ulong stream, int element)
{
	for (int i = 0; i < self.count && i < MAX_WATCH; i++)
	{
		if (self.types[i] == type && self.streams[i] == stream && self.elements[i] == element) return true;
	}
	return false;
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
	assert(self.server.register_stream(lmp::MOVEMENT_STREAM, Policy.COVERED, no_groups, 3 * lmp::MOVEMENT_ELEMENT,
		lmp::MOVEMENT_ELEMENT));
	assert(self.server.register_stream(lmp::BLOCK_STREAM, Policy.COVERED, no_groups, 3 * lmp::BLOCK_ELEMENT,
		lmp::BLOCK_ELEMENT));
	assert(self.server.register_stream(lmp::STATUS_STREAM, Policy.COVERED, no_groups, 3 * lmp::STATUS_ELEMENT,
		lmp::STATUS_ELEMENT));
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
	char[40] element;
	for (int i = 0; i < 40; i++) element[i] = (char)i;
	assert(pub.preview_covered(lmp::MOVEMENT_STREAM, group, 1, 40, element[..]) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	ClientCore* s = sub;
	CoveredRx* rx = s.stream(lmp::MOVEMENT_STREAM).covered;
	assert(rx != null);
	assert(rx.get(group, 1).len == 40);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::MOVEMENT_STREAM, 40));
	w.server.direct_coverage(w.server.slot_of_conn(1), lmp::MOVEMENT_STREAM, 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(rx.coverage(group) == 1);
	assert(rx.get(group, 1).len == 0);
	assert(s.metrics.coverage_received == 1);
	assert(w.watched[2].has_type(EventType.CHECKPOINT, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_element(EventType.CHECKPOINT, lmp::MOVEMENT_STREAM, 40));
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
	// Relay mode subscriber gets relayed COVERED elements without a route.
	char[40] element;
	for (int i = 0; i < 40; i++) element[i] = (char)(i + 7);
	w.server.relay(pub_slot, lmp::MOVEMENT_STREAM, 1, 40, element[..]);
	w.run(w.net.now + 10 * lmp::MS);
	ClientCore* sub = &w.clients[2];
	CoveredRx* rx = sub.stream(lmp::MOVEMENT_STREAM).covered;
	assert(sub.metrics.relayed_received == 1);
	assert(rx.get(group, 1).len == 40);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::MOVEMENT_STREAM, 40));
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
	w.server.direct_coverage(pub_slot, lmp::MOVEMENT_STREAM, 1);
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

fn ulong grant_between(ClientCore* client, ulong publisher)
{
	foreach (&g : client.grants)
	{
		if (g.used && g.subscriber == client.session && g.publisher == publisher) return g.id;
	}
	return 0;
}

fn void covered_streams_are_advertised_and_settle_independently() @test
{
	World* w = mem::new(World);
	w.init(16);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1);
	w.join(2);
	w.run(100 * lmp::MS);
	ClientCore* pub = &w.clients[1];
	ClientCore* sub = &w.clients[2];
	// The server advertised every registered COVERED stream with its fixed element semantics.
	ClientStream* movement = sub.stream(lmp::MOVEMENT_STREAM);
	ClientStream* block = sub.stream(lmp::BLOCK_STREAM);
	ClientStream* status = sub.stream(lmp::STATUS_STREAM);
	assert(movement && movement.covered && movement.covered.element == lmp::MOVEMENT_ELEMENT);
	assert(block && block.covered && block.covered.element == lmp::BLOCK_ELEMENT);
	assert(status && status.covered && status.covered.element == lmp::STATUS_ELEMENT);
	assert(movement.payload_bound == 3 * lmp::MOVEMENT_ELEMENT && block.payload_bound == 3 * lmp::BLOCK_ELEMENT);
	assert(status.payload_bound == 3 * lmp::STATUS_ELEMENT);
	assert(w.connect_pair(1, 2));
	w.run(w.net.now + 10 * lmp::MS);
	ulong group = pub.publication_group(lmp::BLOCK_STREAM);
	assert(group == pub.session);
	char[40] move;
	char[12] block_bytes;
	char[123] status_bytes;
	for (int i = 0; i < 40; i++) move[i] = (char)(i + 1);
	for (int i = 0; i < 12; i++) block_bytes[i] = (char)(i + 11);
	for (int i = 0; i < 123; i++) status_bytes[i] = (char)(i + 21);
	long now = w.net.now;
	assert(pub.direct_publish_covered(lmp::MOVEMENT_STREAM, 1, move[..], now) == 1);
	assert(pub.direct_publish_covered(lmp::BLOCK_STREAM, 1, block_bytes[..], now) == 1);
	assert(pub.direct_publish_covered(lmp::STATUS_STREAM, 1, status_bytes[..], now) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	CoveredRx* move_rx = sub.stream(lmp::MOVEMENT_STREAM).covered;
	CoveredRx* block_rx = sub.stream(lmp::BLOCK_STREAM).covered;
	CoveredRx* status_rx = sub.stream(lmp::STATUS_STREAM).covered;
	assert(move_rx.get(pub.session, 1).len == lmp::MOVEMENT_ELEMENT);
	assert(block_rx.get(pub.session, 1).len == lmp::BLOCK_ELEMENT);
	assert(status_rx.get(pub.session, 1).len == lmp::STATUS_ELEMENT);
	assert(block_rx.get(pub.session, 1)[0] == block_bytes[0]);
	assert(status_rx.get(pub.session, 1)[0] == status_bytes[0]);
	assert(move_rx.get(pub.session, 1)[0] == move[0]);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::BLOCK_STREAM));
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::STATUS_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::MOVEMENT_STREAM, lmp::MOVEMENT_ELEMENT));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::BLOCK_STREAM, lmp::BLOCK_ELEMENT));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::STATUS_STREAM, lmp::STATUS_ELEMENT));
	// A second block preview batches on its own stream without disturbing the other streams.
	assert(pub.direct_publish_covered(lmp::BLOCK_STREAM, 2, block_bytes[..], now + 1) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.get(pub.session, 1).len == lmp::BLOCK_ELEMENT);
	assert(block_rx.get(pub.session, 2).len == lmp::BLOCK_ELEMENT);
	// Coverage on stream 3 settles only stream 3.
	int pub_conn = w.server.slot_of_conn(1);
	w.server.direct_coverage(pub_conn, lmp::BLOCK_STREAM, 2);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.coverage(pub.session) == 2);
	assert(block_rx.get(pub.session, 1).len == 0 && block_rx.get(pub.session, 2).len == 0);
	assert(move_rx.coverage(pub.session) == 0 && move_rx.get(pub.session, 1).len == lmp::MOVEMENT_ELEMENT);
	assert(status_rx.coverage(pub.session) == 0 && status_rx.get(pub.session, 1).len == lmp::STATUS_ELEMENT);
	assert(w.watched[2].has_type(EventType.CHECKPOINT, lmp::BLOCK_STREAM));
	assert(w.watched[2].has_element(EventType.CHECKPOINT, lmp::BLOCK_STREAM, lmp::BLOCK_ELEMENT));
	// The local checkpoint entry point is stream-aware too.
	sub.covered_checkpoint(lmp::STATUS_STREAM, pub.session, 1, w.net.now);
	assert(status_rx.coverage(pub.session) == 1 && status_rx.get(pub.session, 1).len == 0);
	assert(move_rx.get(pub.session, 1).len == lmp::MOVEMENT_ELEMENT);
	// Coverage past a sequence gap still settles the stream.
	w.server.direct_coverage(pub_conn, lmp::MOVEMENT_STREAM, 5);
	w.run(w.net.now + 10 * lmp::MS);
	assert(move_rx.coverage(pub.session) == 5 && move_rx.get(pub.session, 1).len == 0);
	// Unknown/non-COVERED streams are refused by the coverage command.
	long invalid = w.server.metrics.invalid;
	w.server.direct_coverage(pub_conn, 99, 1);
	assert(w.server.metrics.invalid == invalid + 1);
	invalid = w.server.metrics.invalid;
	w.server.direct_coverage(pub_conn, lmp::OPERATION_STREAM, 1);
	assert(w.server.metrics.invalid == invalid + 1);
}

fn void covered_stream_validation_dedup_late_expiry_and_unauthorized() @test
{
	World* w = mem::new(World);
	w.init(17);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1);
	w.join(2);
	w.run(100 * lmp::MS);
	ClientCore* pub = &w.clients[1];
	ClientCore* sub = &w.clients[2];
	assert(w.connect_pair(1, 2));
	w.run(w.net.now + 10 * lmp::MS);
	ulong group = pub.publication_group(lmp::BLOCK_STREAM);
	char[12] block_bytes;
	for (int i = 0; i < 12; i++) block_bytes[i] = (char)(i + 31);
	CoveredRx* block_rx = sub.stream(lmp::BLOCK_STREAM).covered;
	long now = w.net.now;
	assert(pub.preview_covered(lmp::BLOCK_STREAM, group, 1, lmp::BLOCK_ELEMENT, block_bytes[..]) == 1);
	w.run(now + 10 * lmp::MS);
	assert(block_rx.get(pub.session, 1).len == lmp::BLOCK_ELEMENT);
	int previews = w.watched[2].count_type(EventType.PREVIEW, lmp::BLOCK_STREAM);
	long duplicates = block_rx.metrics.duplicates;
	// A duplicate sequence is stored once and does not extend the preview deadline or emit again.
	assert(pub.preview_covered(lmp::BLOCK_STREAM, group, 1, lmp::BLOCK_ELEMENT, block_bytes[..]) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].count_type(EventType.PREVIEW, lmp::BLOCK_STREAM) == previews);
	assert(block_rx.metrics.duplicates == duplicates + 1);
	ulong grant = grant_between(sub, pub.session);
	assert(grant != 0);
	char[lmp::PACKET_CEILING] bytes;
	// Wrong grant id on a valid peer link: unauthorized, not stored.
	Msg forged = lmp::msg(MsgType.PREVIEW, grant + 1000, pub.session, lmp::BLOCK_STREAM, 2);
	forged.flags = (char)(0x80 | lmp::BLOCK_ELEMENT);
	forged.payload = block_bytes[..];
	int n = lmp::encode(&forged, bytes[..]);
	assert(n > 0);
	long unauthorized = sub.metrics.unauthorized_previews;
	sub.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(sub.metrics.unauthorized_previews == unauthorized + 1);
	assert(block_rx.get(pub.session, 2).len == 0);
	// Valid grant but wrong element size for the stream: dropped as malformed.
	Msg wrong_size = lmp::msg(MsgType.PREVIEW, grant, pub.session, lmp::BLOCK_STREAM, 2);
	char[13] odd;
	wrong_size.flags = (char)(0x80 | 13);
	wrong_size.payload = odd[..];
	n = lmp::encode(&wrong_size, bytes[..]);
	assert(n > 0);
	long peer_invalid = sub.metrics.peer_invalid;
	sub.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(sub.metrics.peer_invalid == peer_invalid + 1);
	assert(block_rx.get(pub.session, 2).len == 0);
	// A COVERED stream preview without the batch flag is unauthorized.
	Msg unbatched = lmp::msg(MsgType.PREVIEW, grant, pub.session, lmp::BLOCK_STREAM, 2);
	unbatched.payload = block_bytes[..];
	n = lmp::encode(&unbatched, bytes[..]);
	assert(n > 0);
	unauthorized = sub.metrics.unauthorized_previews;
	sub.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(sub.metrics.unauthorized_previews == unauthorized + 1);
	// Publish a fresh sequence, settle it, then a late copy is ignored.
	assert(pub.preview_covered(lmp::BLOCK_STREAM, group, 2, lmp::BLOCK_ELEMENT, block_bytes[..]) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.get(pub.session, 2).len == lmp::BLOCK_ELEMENT);
	w.server.direct_coverage(w.server.slot_of_conn(1), lmp::BLOCK_STREAM, 2);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.coverage(pub.session) == 2);
	long late = block_rx.metrics.late;
	assert(pub.preview_covered(lmp::BLOCK_STREAM, group, 2, lmp::BLOCK_ELEMENT, block_bytes[..]) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.metrics.late > late);
	// An unsettled status preview expires with the stream and element size on the event.
	char[123] status_bytes;
	for (int i = 0; i < 123; i++) status_bytes[i] = (char)(i + 41);
	assert(pub.preview_covered(lmp::STATUS_STREAM, group, 1, lmp::STATUS_ELEMENT, status_bytes[..]) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	CoveredRx* status_rx = sub.stream(lmp::STATUS_STREAM).covered;
	assert(status_rx.get(pub.session, 1).len == lmp::STATUS_ELEMENT);
	w.run(w.net.now + w.config.expiry_initial + 100 * lmp::MS);
	assert(w.watched[2].has_type(EventType.EXPIRE, lmp::STATUS_STREAM));
	assert(w.watched[2].has_element(EventType.EXPIRE, lmp::STATUS_STREAM, lmp::STATUS_ELEMENT));
	assert(status_rx.get(pub.session, 1).len == 0);
}

fn void relay_is_stream_aware_and_validates_elements() @test
{
	World* w = mem::new(World);
	w.init(18);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1);
	w.join(2, lmp::MODE_RELAY);
	w.run(100 * lmp::MS);
	int pub_slot = w.interest(1, 2);
	ulong group = w.server.session_id(pub_slot);
	ClientCore* sub = &w.clients[2];
	char[12] block_bytes;
	char[123] status_bytes;
	for (int i = 0; i < 12; i++) block_bytes[i] = (char)(i + 51);
	for (int i = 0; i < 123; i++) status_bytes[i] = (char)(i + 61);
	w.server.relay(pub_slot, lmp::BLOCK_STREAM, 1, lmp::BLOCK_ELEMENT, block_bytes[..]);
	w.server.relay(pub_slot, lmp::STATUS_STREAM, 1, lmp::STATUS_ELEMENT, status_bytes[..]);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.metrics.relayed_received == 2);
	CoveredRx* block_rx = sub.stream(lmp::BLOCK_STREAM).covered;
	CoveredRx* status_rx = sub.stream(lmp::STATUS_STREAM).covered;
	assert(block_rx.get(group, 1).len == lmp::BLOCK_ELEMENT);
	assert(status_rx.get(group, 1).len == lmp::STATUS_ELEMENT);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::BLOCK_STREAM));
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::STATUS_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::BLOCK_STREAM, lmp::BLOCK_ELEMENT));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::STATUS_STREAM, lmp::STATUS_ELEMENT));
	// Wrong element size and unknown streams are rejected without storing anything.
	long invalid = w.server.metrics.invalid;
	w.server.relay(pub_slot, lmp::BLOCK_STREAM, 2, 5, block_bytes[:5]);
	assert(w.server.metrics.invalid == invalid + 1);
	invalid = w.server.metrics.invalid;
	w.server.relay(pub_slot, 99, 1, lmp::BLOCK_ELEMENT, block_bytes[..]);
	assert(w.server.metrics.invalid == invalid + 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.get(group, 2).len == 0);
	// Coverage settles only the addressed stream.
	w.server.direct_coverage(pub_slot, lmp::BLOCK_STREAM, 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.coverage(group) == 1 && block_rx.get(group, 1).len == 0);
	assert(status_rx.coverage(group) == 0 && status_rx.get(group, 1).len == lmp::STATUS_ELEMENT);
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
	w.server.direct_coverage(w.server.slot_of_conn(9), lmp::MOVEMENT_STREAM, 3);
	Msg rtt = lmp::msg(MsgType.RTT_REPORT, 5);
	char[lmp::PACKET_CEILING] bytes;
	int n = lmp::encode(&rtt, bytes[..]);
	w.server.on_receive(9, lmp::CHANNEL_CONTROL, bytes[:n], w.net.now);
	assert(w.server.metrics.invalid == invalid + 1);
	assert(w.server.outbox.count == 0);
}
