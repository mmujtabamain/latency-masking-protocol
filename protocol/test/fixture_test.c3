module lmp_test_fixture;

import lmp;
import std::core::mem;
import std::io;

// The second application fixture: a headless shared list of opaque byte strings. Two publishers
// append concurrently; the server accepts, transforms or rejects each entry by a deterministic
// script; every subscriber shows pending entries separately and commits entries in revision
// order. No movement or rendering code is linked into this fixture.

const ulong STREAM = 1;
const ulong GROUP = 10;
const int MAX_ENTRIES = 512;
const int CLIENTS = 4;

struct Entry
{
	int length;
	char[24] bytes;
}

struct ListState
{
	Entry[MAX_ENTRIES] entries;
	int count;
}

fn void ListState.append(&self, char[] bytes)
{
	assert(self.count < MAX_ENTRIES && bytes.len <= 24);
	Entry* e = &self.entries[self.count++];
	e.length = (int)bytes.len;
	if (bytes.len) e.bytes[:bytes.len] = bytes[..];
}

fn bool ListState.equals(&self, ListState* other)
{
	if (self.count != other.count) return false;
	for (int i = 0; i < self.count; i++)
	{
		Entry* a = &self.entries[i];
		Entry* b = &other.entries[i];
		if (a.length != b.length || (a.length && !mem::equals((char*)&a.bytes, (char*)&b.bytes, a.length))) return false;
	}
	return true;
}

fn int ListState.serialize(&self, char[] out)
{
	int at;
	out[at++] = (char)(self.count >> 8);
	out[at++] = (char)self.count;
	for (int i = 0; i < self.count; i++)
	{
		Entry* e = &self.entries[i];
		out[at++] = (char)e.length;
		if (e.length) out[at:e.length] = e.bytes[:e.length];
		at += e.length;
	}
	return at;
}

fn void ListState.load(&self, char[] bytes)
{
	self.count = 0;
	if (bytes.len < 2) return;
	int count = (int)bytes[0] << 8 | bytes[1];
	int at = 2;
	for (int i = 0; i < count; i++)
	{
		int length = bytes[at++];
		self.append(bytes[at:length]);
		at += length;
	}
}

struct Fixture
{
	SimNet* net;
	ServerCore server;
	ListState server_list;
	ClientCore[CLIENTS + 1] clients;   // index = endpoint (1..CLIENTS)
	ListState[CLIENTS + 1] lists;
	bool[CLIENTS + 1] connected;
	long accepted;
	long rejected;
	long[CLIENTS + 1] delivered;
}

// Deterministic decision script: rejects entries whose first byte is 0 mod 4, transforms those
// that are 1 mod 4 (appends 0xEE), accepts the rest and every empty entry.
fn Decision decide(void* context, ulong stream, OpId id, char[] payload, char[] scratch)
{
	Fixture* f = (Fixture*)context;
	if (payload.len && payload[0] % 4 == 0)
	{
		f.rejected++;
		return { .outcome = Outcome.REJECTED, .reason = lmp::REJECT_APPLICATION };
	}
	f.accepted++;
	if (payload.len && payload[0] % 4 == 1 && payload.len < 23)
	{
		scratch[:payload.len] = payload[..];
		scratch[payload.len] = 0xEE;
		char[] canonical = scratch[:payload.len + 1];
		f.server_list.append(canonical);
		return { .outcome = Outcome.TRANSFORMED, .bytes = canonical };
	}
	f.server_list.append(payload);
	return { .outcome = Outcome.ACCEPTED };
}

fn int baseline(void* context, ulong stream, char[] out)
{
	Fixture* f = (Fixture*)context;
	return f.server_list.serialize(out);
}

struct ClientContext
{
	Fixture* fixture;
	int index;
}

ClientContext[CLIENTS + 1] g_contexts;

fn void on_event(void* context, Event* e)
{
	ClientContext* c = (ClientContext*)context;
	if (e.type != EventType.DELIVER) return;
	c.fixture.lists[c.index].append(e.payload);
	c.fixture.delivered[c.index]++;
}

fn void install(void* context, ulong stream, ulong revision, char[] state)
{
	ClientContext* c = (ClientContext*)context;
	c.fixture.lists[c.index].load(state);
}

fn void Fixture.init(&self, ulong seed)
{
	*self = {};
	self.net = mem::new(SimNet);
	self.net.init(seed);
	self.server.init(lmp::default_config(), 7, { .context = self, .decide = &decide, .baseline = &baseline });
	ulong[1] groups = { GROUP };
	assert(self.server.register_stream(STREAM, Policy.SPECULATIVE, groups[..], 24));
}

fn void Fixture.free(&self)
{
	for (int i = 1; i <= CLIENTS; i++) if (self.connected[i]) self.clients[i].free();
	self.server.free();
	self.net.free();
	mem::free(self.net);
}

fn void Fixture.connect(&self, int index, bool publish, bool subscribe)
{
	g_contexts[index] = { self, index };
	ClientCore* c = &self.clients[index];
	c.init(lmp::default_config(), 0, 0, { .context = &g_contexts[index], .on_event = &on_event, .install = &install });
	self.connected[index] = true;
	assert(self.server.on_connect(index, index, 0x7F000001, (ushort)(40000 + index)) != 0);
	c.start();
	if (publish) c.subscribe(GROUP, lmp::ROLE_PUBLISH);
	if (subscribe) c.subscribe(GROUP, lmp::ROLE_SUBSCRIBE);
}

fn void Fixture.flush(&self)
{
	while (Out* o = self.server.outbox.pop()) self.net.send(0, o.conn, o.channel, o.bytes[:o.length]);
	for (int i = 1; i <= CLIENTS; i++)
	{
		if (!self.connected[i]) continue;
		while (Out* o = self.clients[i].outbox.pop())
		{
			int to = o.conn == lmp::UPSTREAM ? 0 : o.conn;
			self.net.send(i, to, o.channel, o.bytes[:o.length]);
		}
	}
}

// Advances simulated time to `until`, delivering every due packet and servicing timers.
fn void Fixture.run(&self, long until)
{
	self.flush();
	SimPacket p;
	while (self.net.next(until, &p))
	{
		if (p.to == 0)
		{
			self.server.on_receive(p.from, p.channel, p.bytes[:p.length], self.net.now);
		}
		else if (self.connected[p.to])
		{
			int conn = p.from == 0 ? lmp::UPSTREAM : p.from;
			self.clients[p.to].on_receive(conn, p.channel, p.bytes[:p.length], self.net.now);
		}
		self.flush();
	}
	self.net.now = until;
	self.server.service(until);
	for (int i = 1; i <= CLIENTS; i++) if (self.connected[i]) self.clients[i].service(until);
	self.flush();
}

fn void Fixture.grant_all(&self, int[] publishers, int[] subscribers)
{
	foreach (p : publishers)
	{
		foreach (s : subscribers)
		{
			if (p == s) continue;
			int ps = self.server.slot_of_conn(p);
			int ss = self.server.slot_of_conn(s);
			assert(self.server.grant(ps, ss, GROUP, self.net.now) != 0);
			assert(self.clients[p].bind_peer(self.clients[s].session, s));
			assert(self.clients[s].bind_peer(self.clients[p].session, p));
		}
	}
}

fn int make_payload(Rng* rng, char[] out)
{
	int length = (int)rng.below(9);
	for (int i = 0; i < length; i++) out[i] = (char)rng.below(256); // zeroes and non-UTF-8 included
	return length;
}

fn void check_converged(Fixture* f, ulong seed, int[] subscribers)
{
	foreach (s : subscribers)
	{
		ClientCore* c = &f.clients[s];
		ClientStream* stream = c.stream(STREAM);
		assert(stream && stream.rx, "seed %d: client %d has no stream", seed, s);
		assert(f.lists[s].equals(&f.server_list), "seed %d: client %d list differs (%d vs %d entries)",
			seed, s, f.lists[s].count, f.server_list.count);
		assert(stream.rx.pending_count == 0, "seed %d: client %d keeps %d pending previews", seed, s, stream.rx.pending_count);
		assert(c.budget.bytes == 0, "seed %d: client %d preview budget not released", seed, s);
	}
}

fn void run_scenario(ulong seed, LinkProfile peer, LinkProfile upstream, bool late_joiner)
{
	Fixture* f = mem::new(Fixture);
	f.init(seed);
	defer
	{
		f.free();
		mem::free(f);
	}
	for (int a = 0; a <= CLIENTS; a++)
	{
		for (int b = 0; b <= CLIENTS; b++)
		{
			if (a == b) continue;
			f.net.set(a, b, a == 0 || b == 0 ? upstream : peer);
		}
	}
	f.connect(1, true, true);
	f.connect(2, true, false);
	f.connect(3, false, true);
	if (!late_joiner) f.connect(4, false, true);
	f.run(200 * lmp::MS);
	int[2] publishers = { 1, 2 };
	int[3] subscribers = { 1, 3, 4 };
	f.grant_all(publishers[..], late_joiner ? subscribers[:2] : subscribers[..]);
	f.run(300 * lmp::MS);

	Rng rng = { seed * 31 + 7 };
	char[24] payload;
	long t = 300 * lmp::MS;
	for (int i = 0; i < 60; i++)
	{
		t += 5 * lmp::MS + rng.below(10 * lmp::MS);
		f.run(t);
		int publisher = rng.below(2) == 0 ? 1 : 2;
		int length = make_payload(&rng, payload[..]);
		OpId id;
		Status status = f.clients[publisher].publish(STREAM, payload[:length], &id);
		assert(status == Status.OK, "seed %d: publish failed with %s", seed, status);
		if (late_joiner && i == 30)
		{
			f.connect(4, false, true);
			f.run(t + lmp::MS);
		}
	}
	// Drain: final checkpoint traffic and preview expiry.
	f.run(t + 6 * lmp::SEC);
	check_converged(f, seed, subscribers[..]);
	Metrics m = f.clients[3].stream(STREAM).rx.metrics;
	assert(m.previews > 0, "seed %d: no previews reached client 3", seed);
	if (seed == 1 || seed == 2 || seed == 100)
	{
		io::printfn("seed %d client 3: previews %d matched %d corrected %d rejected %d late %d dup %d expired %d",
			seed, m.previews, m.matched, m.corrected, m.rejected, m.late, m.duplicates, m.expired);
	}
	assert(f.accepted + f.rejected == 60, "seed %d: server decided %d of 60", seed, f.accepted + f.rejected);
	assert(f.server_list.count == f.accepted);
}

fn void list_fixture_converges_on_a_clean_network() @test
{
	run_scenario(1, { .delay = 2 * lmp::MS }, { .delay = 40 * lmp::MS }, false);
}

fn void list_fixture_converges_under_duplicate_reorder_and_loss() @test
{
	for (ulong seed = 1; seed <= 24; seed++)
	{
		LinkProfile peer = { .delay = 1 * lmp::MS, .jitter = 30 * lmp::MS, .loss = 0.2, .duplicate = 0.3 };
		LinkProfile upstream = { .delay = 30 * lmp::MS, .jitter = 20 * lmp::MS, .loss = 0.1 };
		run_scenario(seed, peer, upstream, seed % 3 == 0);
	}
}

fn void list_fixture_converges_when_previews_arrive_late_or_never() @test
{
	for (ulong seed = 100; seed <= 108; seed++)
	{
		// Slower peers than the server: previews are late copies and must be suppressed.
		LinkProfile peer = { .delay = 200 * lmp::MS, .jitter = 50 * lmp::MS, .loss = 0.5 };
		LinkProfile upstream = { .delay = 5 * lmp::MS };
		run_scenario(seed, peer, upstream, false);
	}
}

fn void list_fixture_identical_sequences_from_two_publishers() @test
{
	Fixture* f = mem::new(Fixture);
	f.init(5);
	defer
	{
		f.free();
		mem::free(f);
	}
	f.connect(1, true, true);
	f.connect(2, true, true);
	f.run(100 * lmp::MS);
	char[1] x = { 2 };
	char[1] y = { 3 };
	OpId a;
	OpId b;
	assert(f.clients[1].publish(STREAM, x[..], &a) == Status.OK);
	assert(f.clients[2].publish(STREAM, y[..], &b) == Status.OK);
	assert(a.sequence == 1 && b.sequence == 1 && a.session != b.session);
	f.run(lmp::SEC);
	int[2] subs = { 1, 2 };
	check_converged(f, 5, subs[..]);
	// Each publisher heard its own decision exactly once.
	assert(f.delivered[1] == 2 && f.delivered[2] == 2);
}

fn void publish_reports_explicit_errors() @test
{
	Fixture* f = mem::new(Fixture);
	f.init(6);
	defer
	{
		f.free();
		mem::free(f);
	}
	f.connect(1, false, true);
	f.run(100 * lmp::MS);
	char[1] x = { 2 };
	char[30] big;
	OpId id;
	assert(f.clients[1].publish(99, x[..], &id) == Status.INVALID_STREAM);
	assert(f.clients[1].publish(STREAM, x[..], &id) == Status.UNAUTHORIZED);
	f.clients[1].subscribe(GROUP, lmp::ROLE_PUBLISH);
	f.run(200 * lmp::MS);
	assert(f.clients[1].publish(STREAM, big[..], &id) == Status.TOO_LARGE);
	assert(f.clients[1].publish(STREAM, x[..], &id) == Status.OK);
}

fn void peers_cannot_send_authority_or_previews_without_a_grant() @test
{
	Fixture* f = mem::new(Fixture);
	f.init(8);
	defer
	{
		f.free();
		mem::free(f);
	}
	f.connect(1, true, true);
	f.connect(3, false, true);
	f.run(200 * lmp::MS);
	ClientCore* c = &f.clients[3];
	assert(c.bind_peer(f.clients[1].session, 1));
	char[lmp::PACKET_CEILING] bytes;
	// A forged canonical event from a peer is ignored.
	Msg forged = lmp::msg(MsgType.CANONICAL, 1, 0, f.clients[1].session, STREAM, 1);
	int n = lmp::encode(&forged, bytes[..]);
	c.on_receive(1, lmp::CHANNEL_EVENTS, bytes[:n], f.net.now);
	assert(f.lists[3].count == 0 && c.metrics.peer_invalid == 1);
	// A preview without a grant is refused.
	Msg preview = lmp::msg(MsgType.PREVIEW, 12345, f.clients[1].session, STREAM, 1);
	n = lmp::encode(&preview, bytes[..]);
	c.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], f.net.now);
	assert(c.metrics.unauthorized_previews == 1 && c.stream(STREAM).rx.pending_count == 0);
	// A forged grant from a peer is ignored too.
	Msg grant = lmp::msg(MsgType.GRANT, 5, f.clients[1].session, c.session, GROUP, 1, 1, 30000);
	n = lmp::encode(&grant, bytes[..]);
	c.on_receive(1, lmp::CHANNEL_CONTROL, bytes[:n], f.net.now);
	assert(!c.grant(5));
}
