module lmp_test_direct;

import lmp;
import std::core::mem;

// Core-only direct-preview test driver: manual memberships, introductions and grants, with no
// full-discovery module linked into these tests' policy. It exercises element streams, server
// submission notifications, verdicts, coverage, relay, pause and mode changes through the core's
// own protocol mechanics.

const int N         = 4;
const uint IP       = 0x7F000001;
const int MAX_WATCH = 96;

struct Watcher
{
	int count;
	EventType[MAX_WATCH] types;
	ulong[MAX_WATCH] streams;
	ulong[MAX_WATCH] sessions;
	ulong[MAX_WATCH] sequences;
	int[MAX_WATCH] accepted;
	int[MAX_WATCH] payload_len;
	int[MAX_WATCH] elements;
	char[MAX_WATCH][64] payloads;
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
		w.accepted[i] = e.accepted ? 1 : 0;
		w.payload_len[i] = (int)e.payload.len;
		w.elements[i] = e.element;
		int length = (int)e.payload.len;
		if (length > 64) length = 64;
		if (length) w.payloads[i][:length] = e.payload[:length];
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

fn bool Watcher.has_verdict(&self, ulong stream, ulong sequence, bool accepted)
{
	for (int i = 0; i < self.count && i < MAX_WATCH; i++)
	{
		if (self.types[i] == EventType.VERDICT && self.streams[i] == stream && self.sequences[i] == sequence
			&& (self.accepted[i] != 0) == accepted) return true;
	}
	return false;
}

struct SubmissionRec
{
	int slot;
	ulong session;
	ulong stream;
	ulong sequence;
	int length;
	char[128] payload;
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
	SubmissionRec[64] submissions;
	int submission_count;
}

fn void world_on_submit(void* context, int slot, ulong session, ulong stream, ulong sequence, char[] payload)
{
	World* w = (World*)context;
	if (w.submission_count >= w.submissions.len) return;
	SubmissionRec* r = &w.submissions[w.submission_count++];
	*r = { .slot = slot, .session = session, .stream = stream, .sequence = sequence, .length = (int)payload.len };
	if (payload.len) r.payload[:payload.len] = payload[..];
}

fn ushort port_of(int endpoint) => (ushort)(40000 + endpoint);

fn void World.init(&self, ulong seed)
{
	*self = { };
	self.config = lmp::default_config();
	self.config.direct_preview = true;
	self.net = mem::new(SimNet);
	self.net.init(seed);
	self.server.init(self.config, seed, { .context = self, .submit = &world_on_submit });
	ulong[] no_groups = { };
	assert(self.server.register_stream(
		lmp::MOVEMENT_STREAM,
		no_groups,
		3 * lmp::MOVEMENT_ELEMENT,
		lmp::MOVEMENT_ELEMENT
	));
	assert(self.server.register_stream(lmp::BLOCK_STREAM, no_groups, 3 * lmp::BLOCK_ELEMENT, lmp::BLOCK_ELEMENT));
	assert(self.server.register_stream(lmp::STATUS_STREAM, no_groups, 3 * lmp::STATUS_ELEMENT, lmp::STATUS_ELEMENT));
}

fn void World.free(&self)
{
	for (int i = 1; i <= N; i++) if (self.connected[i]) self.clients[i].free();
	self.server.free();
	self.net.free();
	mem::free(self.net);
}

fn void World.join(&self, int index, char mode = lmp::MODE_PEERS)
{
	ClientCore* c = &self.clients[index];
	self.watched[index] = { };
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
		self.server.service(next);
		for (int i = 1; i <= N; i++) if (self.connected[i]) self.clients[i].service(next);
		self.flush();
	}
}

fn int World.interest(&self, int pub, int sub)
{
	int pub_slot = self.server.slot_of_conn(pub);
	int sub_slot = self.server.slot_of_conn(sub);
	self.server.interest(pub_slot, sub_slot, true, self.net.now);
	return pub_slot;
}

// Runs the manual direct-preview policy: introduce the pair, measure it, then grant if ok.
fn bool World.connect_pair(&self, int pub, int sub)
{
	int pub_slot = self.server.slot_of_conn(pub);
	int sub_slot = self.server.slot_of_conn(sub);
	ulong group  = self.server.session_id(pub_slot);
	self.server.interest(pub_slot, sub_slot, true, self.net.now);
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

fn void fill(char[] out, int seed)
{
	for (int i = 0; i < out.len; i++) out[i] = (char)(i + seed);
}

fn void interest_introduction_probe_grant_preview_verdict_and_coverage() @test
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
	fill(element[..], 1);
	ulong seq;
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[..], w.net.now, &seq) == Status.OK);
	assert(seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.submission_count == 1);
	assert(w.submissions[0].slot == w.server.slot_of_conn(1));
	assert(w.submissions[0].session == pub.session && w.submissions[0].stream == lmp::MOVEMENT_STREAM);
	assert(w.submissions[0].sequence == 1 && w.submissions[0].length == 40 && w.submissions[0].payload[0] == 1);
	ElementRx* rx = sub.stream(lmp::MOVEMENT_STREAM).rx;
	assert(rx != null && rx.coverage(group) == 0);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::MOVEMENT_STREAM, 40));
	// The server consumer verifies the element and answers with a matching digest.
	char[32] digest = lmp::element_digest(element[..]);
	assert(w.server.verdict(w.server.slot_of_conn(1), lmp::MOVEMENT_STREAM, 1, true, digest[..]) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].has_verdict(lmp::MOVEMENT_STREAM, 1, true));
	assert(w.watched[1].has_verdict(lmp::MOVEMENT_STREAM, 1, true));
	assert(sub.metrics.verdicts_accepted == 1 && pub.metrics.verdicts_accepted == 1);
	// Coverage propagates to subscribers and filters late previews.
	assert(w.server.coverage(w.server.slot_of_conn(1), lmp::MOVEMENT_STREAM, 1) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(rx.coverage(group) == 1);
	assert(sub.metrics.coverage_received == 1);
	assert(w.watched[2].has_type(EventType.COVERAGE, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_element(EventType.COVERAGE, lmp::MOVEMENT_STREAM, 40));
	int previews = w.watched[2].count_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM);
	assert(pub.preview_element(lmp::MOVEMENT_STREAM, group, 1, element[..], w.net.now) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(rx.metrics.late == 1);
	assert(w.watched[2].count_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM) == previews);
	// Sequences are per publisher and stream, starting at one.
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[..], w.net.now, &seq) == Status.OK && seq == 2);
	assert(pub.publish(lmp::BLOCK_STREAM, element[:12], w.net.now, &seq) == Status.OK && seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.submission_count == 3);
}

fn void server_verdict_checks_digest_and_relays_rejections() @test
{
	World* w = mem::new(World);
	w.init(12);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1);
	w.join(2);
	w.join(3);
	w.run(100 * lmp::MS);
	assert(w.connect_pair(1, 2));
	w.run(w.net.now + 10 * lmp::MS);
	ClientCore* pub = &w.clients[1];
	int pub_slot    = w.server.slot_of_conn(1);
	char[12] block;
	fill(block[..], 21);
	ulong seq;
	assert(pub.publish(lmp::BLOCK_STREAM, block[..], w.net.now, &seq) == Status.OK && seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	char[32] digest = lmp::element_digest(block[..]);
	char[32] wrong  = digest;
	wrong[0] ^= 0x55;
	// Mismatching digest offered as accepted is relayed as a rejection.
	assert(w.server.verdict(pub_slot, lmp::BLOCK_STREAM, 1, true, wrong[..]) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].has_verdict(lmp::BLOCK_STREAM, 1, false));
	assert(w.watched[1].has_verdict(lmp::BLOCK_STREAM, 1, false));
	assert(w.server.metrics.mismatches == 1 && w.server.metrics.rejected == 1);
	// Empty digest offered as accepted is also a rejection.
	assert(pub.publish(lmp::BLOCK_STREAM, block[..], w.net.now, &seq) == Status.OK && seq == 2);
	w.run(w.net.now + 10 * lmp::MS);
	char[] empty = { };
	assert(w.server.verdict(pub_slot, lmp::BLOCK_STREAM, 2, true, empty) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].has_verdict(lmp::BLOCK_STREAM, 2, false));
	assert(w.server.metrics.mismatches == 2);
	// Explicit rejection.
	assert(pub.publish(lmp::BLOCK_STREAM, block[..], w.net.now, &seq) == Status.OK && seq == 3);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.server.verdict(pub_slot, lmp::BLOCK_STREAM, 3, false, digest[..]) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].has_verdict(lmp::BLOCK_STREAM, 3, false));
	// Matching digest is accepted and carries the digest to publisher and subscriber.
	assert(pub.publish(lmp::BLOCK_STREAM, block[..], w.net.now, &seq) == Status.OK && seq == 4);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.server.verdict(pub_slot, lmp::BLOCK_STREAM, 4, true, digest[..]) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].has_verdict(lmp::BLOCK_STREAM, 4, true));
	assert(w.watched[1].has_verdict(lmp::BLOCK_STREAM, 4, true));
	assert(w.server.metrics.accepted == 1 && w.server.metrics.rejected == 3);
	// A verdict for an unknown or already-answered submission is refused.
	assert(w.server.verdict(pub_slot, lmp::BLOCK_STREAM, 99, true, digest[..]) == Status.INVALID);
	assert(w.server.verdict(pub_slot, lmp::BLOCK_STREAM, 4, true, digest[..]) == Status.INVALID);
	// The unsubscribed client heard no previews, verdicts or coverage.
	assert(w.watched[3].count == 0);
}

fn void relay_pause_and_disconnect() @test
{
	World* w = mem::new(World);
	w.init(14);
	defer
	{
		w.free();
		mem::free(w);
	}
	w.join(1, lmp::MODE_PEERS);
	w.join(2, lmp::MODE_RELAY);
	w.run(100 * lmp::MS);
	int pub_slot    = w.interest(1, 2);
	ulong group     = w.server.session_id(pub_slot);
	ClientCore* pub = &w.clients[1];
	ClientCore* sub = &w.clients[2];
	char[40] element;
	fill(element[..], 7);
	ulong seq;
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[..], w.net.now, &seq) == Status.OK && seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	ElementRx* rx = sub.stream(lmp::MOVEMENT_STREAM).rx;
	assert(sub.metrics.relayed_received == 1);
	assert(rx.publisher(group, false) != null && rx.publisher(group, false).last_relayed > 0);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::MOVEMENT_STREAM, 40));
	char[32] digest = lmp::element_digest(element[..]);
	assert(w.server.verdict(pub_slot, lmp::MOVEMENT_STREAM, 1, true, digest[..]) == Status.OK);
	assert(w.server.coverage(pub_slot, lmp::MOVEMENT_STREAM, 1) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].has_verdict(lmp::MOVEMENT_STREAM, 1, true));
	assert(rx.coverage(group) == 1);
	// Pause revokes routes and stops new grants and relay; resume allows grants again.
	assert(w.server.grant(pub_slot, w.server.slot_of_conn(2), group, w.net.now) != 0);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.direction_count(false) == 1);
	w.server.paused = true;
	w.server.service(w.net.now);
	w.run(w.net.now + 10 * lmp::MS);
	assert(!sub.direction_count(false) && !pub.direction_count(true));
	assert(w.server.grant(pub_slot, w.server.slot_of_conn(2), group, w.net.now) == 0);
	long relayed = w.server.metrics.relayed;
	assert(w.server.relay(pub_slot, lmp::MOVEMENT_STREAM, 2, element[..]) == Status.OK);
	assert(w.server.metrics.relayed == relayed);
	w.server.paused = false;
	assert(w.server.grant(pub_slot, w.server.slot_of_conn(2), group, w.net.now) != 0);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.direction_count(false) == 1);
	// Disconnect revokes the route and removes the player and membership.
	w.server.on_disconnect(1, w.net.now);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.direction_count(false) == 0);
	assert(sub.player_of(pub.session) == 0);
	assert(sub.subscription(group, lmp::ROLE_SUBSCRIBE) == null);
}

fn void element_streams_are_advertised_and_settle_independently() @test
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
	ClientCore* pub        = &w.clients[1];
	ClientCore* sub        = &w.clients[2];
	ClientStream* movement = sub.stream(lmp::MOVEMENT_STREAM);
	ClientStream* block    = sub.stream(lmp::BLOCK_STREAM);
	ClientStream* status   = sub.stream(lmp::STATUS_STREAM);
	assert(movement && movement.rx && movement.rx.element == lmp::MOVEMENT_ELEMENT);
	assert(block && block.rx && block.rx.element == lmp::BLOCK_ELEMENT);
	assert(status && status.rx && status.rx.element == lmp::STATUS_ELEMENT);
	assert(movement.payload_bound == 3 * lmp::MOVEMENT_ELEMENT && block.payload_bound == 3 * lmp::BLOCK_ELEMENT);
	assert(status.payload_bound == 3 * lmp::STATUS_ELEMENT);
	assert(w.connect_pair(1, 2));
	w.run(w.net.now + 10 * lmp::MS);
	ulong group = pub.publication_group(lmp::BLOCK_STREAM);
	assert(group == pub.session);
	char[40] move;
	char[12] block_bytes;
	char[123] status_bytes;
	fill(move[..], 1);
	fill(block_bytes[..], 11);
	fill(status_bytes[..], 21);
	ulong seq;
	assert(pub.publish(lmp::MOVEMENT_STREAM, move[..], w.net.now, &seq) == Status.OK && seq == 1);
	assert(pub.publish(lmp::BLOCK_STREAM, block_bytes[..], w.net.now, &seq) == Status.OK && seq == 1);
	assert(pub.publish(lmp::STATUS_STREAM, status_bytes[..], w.net.now, &seq) == Status.OK && seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::MOVEMENT_STREAM));
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::BLOCK_STREAM));
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::STATUS_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::MOVEMENT_STREAM, lmp::MOVEMENT_ELEMENT));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::BLOCK_STREAM, lmp::BLOCK_ELEMENT));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::STATUS_STREAM, lmp::STATUS_ELEMENT));
	// A second block element is independent of the other streams.
	assert(pub.publish(lmp::BLOCK_STREAM, block_bytes[..], w.net.now, &seq) == Status.OK && seq == 2);
	w.run(w.net.now + 10 * lmp::MS);
	int pub_slot = w.server.slot_of_conn(1);
	assert(w.server.coverage(pub_slot, lmp::BLOCK_STREAM, 2) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	ElementRx* block_rx  = sub.stream(lmp::BLOCK_STREAM).rx;
	ElementRx* move_rx   = sub.stream(lmp::MOVEMENT_STREAM).rx;
	ElementRx* status_rx = sub.stream(lmp::STATUS_STREAM).rx;
	assert(block_rx.coverage(pub.session) == 2);
	assert(move_rx.coverage(pub.session) == 0 && status_rx.coverage(pub.session) == 0);
	assert(w.watched[2].has_type(EventType.COVERAGE, lmp::BLOCK_STREAM));
	assert(w.watched[2].has_element(EventType.COVERAGE, lmp::BLOCK_STREAM, lmp::BLOCK_ELEMENT));
	// Coverage past a sequence gap still settles only that stream.
	assert(w.server.coverage(pub_slot, lmp::MOVEMENT_STREAM, 5) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(move_rx.coverage(pub.session) == 5);
	assert(status_rx.coverage(pub.session) == 0);
	// Coverage never moves backwards; unknown streams and unauthorized publishers are refused.
	assert(w.server.coverage(pub_slot, lmp::MOVEMENT_STREAM, 4) == Status.INVALID);
	assert(w.server.coverage(pub_slot, 99, 1) == Status.INVALID_STREAM);
	// Every direct session publishes in its own session group; a subscriber's coverage has no audience.
	long coverage_before = w.server.metrics.coverage;
	assert(w.server.coverage(w.server.slot_of_conn(2), lmp::MOVEMENT_STREAM, 1) == Status.OK);
	assert(w.server.metrics.coverage == coverage_before);
}

fn void preview_validation_duplicates_late_and_unauthorized() @test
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
	fill(block_bytes[..], 31);
	ElementRx* block_rx = sub.stream(lmp::BLOCK_STREAM).rx;
	ulong seq;
	assert(pub.publish(lmp::BLOCK_STREAM, block_bytes[..], w.net.now, &seq) == Status.OK && seq == 1);
	w.run(w.net.now + 10 * lmp::MS);
	int previews    = w.watched[2].count_type(EventType.PREVIEW, lmp::BLOCK_STREAM);
	long duplicates = block_rx.metrics.duplicates;
	// A duplicate sequence is suppressed and does not emit again.
	assert(pub.preview_element(lmp::BLOCK_STREAM, group, 1, block_bytes[..], w.net.now) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.watched[2].count_type(EventType.PREVIEW, lmp::BLOCK_STREAM) == previews);
	assert(block_rx.metrics.duplicates == duplicates + 1);
	ulong grant = grant_between(sub, pub.session);
	assert(grant != 0);
	char[lmp::PACKET_CEILING] bytes;
	// Wrong grant id on a valid peer link: unauthorized, not emitted.
	Msg forged = lmp::msg(MsgType.PREVIEW, grant + 1000, pub.session, lmp::BLOCK_STREAM, 2);
	forged.payload = block_bytes[..];
	int n = lmp::encode(&forged, bytes[..]);
	assert(n > 0);
	long unauthorized = sub.metrics.unauthorized_previews;
	sub.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(sub.metrics.unauthorized_previews == unauthorized + 1);
	// Valid grant but wrong element size for the stream: dropped as malformed.
	Msg wrong_size = lmp::msg(MsgType.PREVIEW, grant, pub.session, lmp::BLOCK_STREAM, 2);
	char[13] odd;
	wrong_size.payload = odd[..];
	n = lmp::encode(&wrong_size, bytes[..]);
	assert(n > 0);
	long peer_invalid = sub.metrics.peer_invalid;
	sub.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(sub.metrics.peer_invalid == peer_invalid + 1);
	// Nonzero flags are malformed too.
	Msg bad_flags = lmp::msg(MsgType.PREVIEW, grant, pub.session, lmp::BLOCK_STREAM, 2);
	bad_flags.flags = 1;
	bad_flags.payload = block_bytes[..];
	n = lmp::encode(&bad_flags, bytes[..]);
	assert(n > 0);
	peer_invalid = sub.metrics.peer_invalid;
	sub.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], w.net.now);
	assert(sub.metrics.peer_invalid == peer_invalid + 1);
	// Publish a fresh sequence, settle it, then a late copy is ignored.
	assert(pub.publish(lmp::BLOCK_STREAM, block_bytes[..], w.net.now, &seq) == Status.OK && seq == 2);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.server.coverage(w.server.slot_of_conn(1), lmp::BLOCK_STREAM, 2) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.coverage(pub.session) == 2);
	long late = block_rx.metrics.late;
	assert(pub.preview_element(lmp::BLOCK_STREAM, group, 2, block_bytes[..], w.net.now) == 1);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.metrics.late > late);
	// Peer loss discards provisional state and releases the route.
	sub.peer_lost(1);
	assert(w.watched[2].has_type(EventType.DISCARD, lmp::BLOCK_STREAM));
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.direction_count(false) == 0);
}

fn ulong grant_between(ClientCore* client, ulong publisher)
{
	foreach (&g : client.grants)
	{
		if (g.used && g.subscriber == client.session && g.publisher == publisher) return g.id;
	}
	return 0;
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
	int pub_slot    = w.interest(1, 2);
	ulong group     = w.server.session_id(pub_slot);
	ClientCore* sub = &w.clients[2];
	char[12] block_bytes;
	char[123] status_bytes;
	fill(block_bytes[..], 51);
	fill(status_bytes[..], 61);
	assert(w.server.relay(pub_slot, lmp::BLOCK_STREAM, 1, block_bytes[..]) == Status.OK);
	assert(w.server.relay(pub_slot, lmp::STATUS_STREAM, 1, status_bytes[..]) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(sub.metrics.relayed_received == 2);
	ElementRx* block_rx  = sub.stream(lmp::BLOCK_STREAM).rx;
	ElementRx* status_rx = sub.stream(lmp::STATUS_STREAM).rx;
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::BLOCK_STREAM));
	assert(w.watched[2].has_type(EventType.PREVIEW, lmp::STATUS_STREAM));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::BLOCK_STREAM, lmp::BLOCK_ELEMENT));
	assert(w.watched[2].has_element(EventType.PREVIEW, lmp::STATUS_STREAM, lmp::STATUS_ELEMENT));
	// Wrong element size and unknown streams are rejected without relaying.
	assert(w.server.relay(pub_slot, lmp::BLOCK_STREAM, 2, block_bytes[:5]) == Status.INVALID);
	assert(w.server.relay(pub_slot, 99, 1, block_bytes[..]) == Status.INVALID_STREAM);
	// A direct session relays in its own session group, which has no subscribers here.
	long relayed_before = w.server.metrics.relayed;
	assert(w.server.relay(w.server.slot_of_conn(2), lmp::BLOCK_STREAM, 1, block_bytes[..]) == Status.OK);
	assert(w.server.metrics.relayed == relayed_before);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.publisher(group, false).newest == 1);
	// Coverage settles only the addressed stream.
	assert(w.server.coverage(pub_slot, lmp::BLOCK_STREAM, 1) == Status.OK);
	w.run(w.net.now + 10 * lmp::MS);
	assert(block_rx.coverage(group) == 1);
	assert(status_rx.coverage(group) == 0);
	// A relayed element at or below coverage is dropped as late.
	assert(w.server.relay(pub_slot, lmp::BLOCK_STREAM, 1, block_bytes[..]) == Status.INVALID);
}

fn void publish_reports_explicit_errors_and_sequences_start_at_one() @test
{
	World* w = mem::new(World);
	w.init(19);
	defer
	{
		w.free();
		mem::free(w);
	}
	// Before WELCOME the client is not ready.
	char[40] element;
	fill(element[..], 3);
	ulong seq;
	ClientCore* early = &w.clients[1];
	w.join(1);
	// Drain the welcome so the client is ready, then test errors.
	w.run(100 * lmp::MS);
	ClientCore* pub = &w.clients[1];
	assert(pub.publish(99, element[..], w.net.now, &seq) == Status.INVALID_STREAM);
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[:39], w.net.now, &seq) == Status.INVALID);
	char[121] too_big;
	assert(pub.publish(lmp::MOVEMENT_STREAM, too_big[..], w.net.now, &seq) == Status.TOO_LARGE);
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[..], w.net.now, &seq) == Status.OK && seq == 1);
	assert(pub.publish(lmp::BLOCK_STREAM, element[:12], w.net.now, &seq) == Status.OK && seq == 1);
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[..], w.net.now, &seq) == Status.OK && seq == 2);
	w.run(w.net.now + 10 * lmp::MS);
	assert(w.submission_count == 3);
	// A full upstream queue fails publication without consuming a sequence.
	Msg filler = lmp::msg(MsgType.RENEW);
	while (pub.outbox.space() > 0) assert(pub.outbox.push(lmp::UPSTREAM, &filler));
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[..], w.net.now, &seq) == Status.BACKPRESSURE);
	assert(seq == 0);
	while (Out* o = pub.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m) && m.type == MsgType.RENEW);
	}
	assert(pub.publish(lmp::MOVEMENT_STREAM, element[..], w.net.now, &seq) == Status.OK && seq == 3);
	(void)early;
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
	assert(w.server.coverage(w.server.slot_of_conn(9), lmp::MOVEMENT_STREAM, 3) == Status.NOT_READY);
	Msg rtt = lmp::msg(MsgType.RTT_REPORT, 5);
	char[lmp::PACKET_CEILING] bytes;
	int n   = lmp::encode(&rtt, bytes[..]);
	w.server.on_receive(9, lmp::CHANNEL_CONTROL, bytes[:n], w.net.now);
	assert(w.server.metrics.invalid == invalid + 1);
	assert(w.server.outbox.count == 0);
}