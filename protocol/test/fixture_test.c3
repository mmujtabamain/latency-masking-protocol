module lmp_test_fixture;

import lmp;
import std::core::mem;

// End-to-end element-stream fixture: two publishers submit elements, the server consumer
// verifies each against a deterministic script and answers with a digest verdict and coverage,
// and subscribers reconcile previews with verdicts and coverage in their own state. Core stores
// no pending previews or rollback state.

const ulong STREAM    = 1;
const ulong GROUP     = 10;
const int CLIENTS     = 4;
const int MAX_ENTRIES = 512;
const int ELEMENT     = 4;

struct Entry
{
	ulong session;
	ulong sequence;
	int length;
	char[ELEMENT] bytes;
}

struct ClientState
{
	Entry[256] pending;
	int pending_count;
	Entry[MAX_ENTRIES] committed;
	int committed_count;
	long previews;
	long verdicts_accepted;
	long verdicts_rejected;
	long coverage;
}

struct Fixture
{
	SimNet* net;
	ServerCore server;
	Entry[MAX_ENTRIES] server_entries;
	int server_count;
	ClientCore[CLIENTS + 1] clients;
	ClientState[CLIENTS + 1] states;
	bool[CLIENTS + 1] connected;
	long accepted;
	long rejected;
}

fn void Fixture.add_server(&self, ulong session, ulong sequence, char[] bytes)
{
	if (self.server_count >= MAX_ENTRIES) return;
	Entry* e = &self.server_entries[self.server_count++];
	*e = { .session = session, .sequence = sequence, .length = (int)bytes.len };
	if (bytes.len) e.bytes[:bytes.len] = bytes[..];
}

fn void fixture_on_submit(void* context, int slot, ulong session, ulong stream, ulong sequence, char[] payload)
{
	Fixture* f      = (Fixture*)context;
	bool accept     = payload.len && payload[0] % 4 != 0;
	char[32] digest = lmp::element_digest(payload[..]);
	char[] d        = { };
	if (accept)
	{
		f.accepted++;
		f.add_server(session, sequence, payload);
		d = digest[..];
	}
	else
	{
		f.rejected++;
	}
	assert(f.server.verdict(slot, stream, sequence, accept, d) == Status.OK);
	assert(f.server.coverage(slot, stream, sequence) == Status.OK);
}

fn int ClientState.find_pending(&self, ulong session, ulong sequence)
{
	for (int i = 0; i < self.pending_count; i++)
	{
		if (self.pending[i].session == session && self.pending[i].sequence == sequence) return i;
	}
	return -1;
}

fn void ClientState.remove_pending(&self, int index)
{
	for (int i = index; i + 1 < self.pending_count; i++) self.pending[i] = self.pending[i + 1];
	self.pending_count--;
}

fn void ClientState.add_pending(&self, ulong session, ulong sequence, char[] bytes)
{
	if (self.find_pending(session, sequence) >= 0) return;
	if (self.pending_count >= self.pending.len) return;
	Entry* e = &self.pending[self.pending_count++];
	*e = { .session = session, .sequence = sequence, .length = (int)bytes.len };
	if (bytes.len) e.bytes[:bytes.len] = bytes[..];
}

fn void ClientState.commit(&self, Entry e)
{
	if (self.committed_count >= self.committed.len) return;
	self.committed[self.committed_count++] = e;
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
	Fixture* f       = c.fixture;
	ClientState* st  = &f.states[c.index];
	switch (e.type)
	{
		case EventType.PREVIEW:
			st.previews++;
			st.add_pending(e.id.session, e.id.sequence, e.payload);
		case EventType.VERDICT:
			int at = st.find_pending(e.id.session, e.id.sequence);
			if (e.accepted)
			{
				st.verdicts_accepted++;
				if (at >= 0)
				{
					Entry entry = st.pending[at];
					st.remove_pending(at);
					st.commit(entry);
				}
			}
			else
			{
				st.verdicts_rejected++;
				if (at >= 0) st.remove_pending(at);
			}
		case EventType.COVERAGE:
			st.coverage++;
			for (int i = 0; i < st.pending_count;)
			{
				if (st.pending[i].session == e.id.session && st.pending[i].sequence <= e.id.sequence)
				{
					st.remove_pending(i);
					continue;
				}
				i++;
			}
		case EventType.DISCARD:
			for (int i = 0; i < st.pending_count;)
			{
				if (st.pending[i].session == e.id.session)
				{
					st.remove_pending(i);
					continue;
				}
				i++;
			}
		default:
	}
}

fn void Fixture.init(&self, ulong seed)
{
	*self = { };
	self.net = mem::new(SimNet);
	self.net.init(seed);
	self.server.init(lmp::default_config(), 7, { .context = self, .submit = &fixture_on_submit });
	ulong[1] groups = { GROUP };
	assert(self.server.register_stream(STREAM, groups[..], 2 * ELEMENT, ELEMENT));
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
	c.init(lmp::default_config(), 0, 0, { .context = &g_contexts[index], .on_event = &on_event });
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

fn ulong Fixture.publish(&self, int index, char[] element)
{
	ulong sequence;
	assert(self.clients[index].publish(STREAM, element, self.net.now, &sequence) == Status.OK);
	self.states[index].add_pending(self.clients[index].session, sequence, element);
	return sequence;
}

fn bool Fixture.has_server_entry(&self, Entry e)
{
	for (int i = 0; i < self.server_count; i++)
	{
		Entry* s = &self.server_entries[i];
		if (s.session != e.session || s.sequence != e.sequence || s.length != e.length) continue;
		if (mem::equals((char*)&s.bytes, (char*)&e.bytes, e.length)) return true;
	}
	return false;
}

fn void check_subset(Fixture* f, int client, bool exact)
{
	ClientState* st = &f.states[client];
	for (int i = 0; i < st.committed_count; i++)
	{
		assert(f.has_server_entry(st.committed[i]), "client %d committed an element the server did not accept", client);
	}
	assert(st.pending_count == 0, "client %d kept %d pending entries", client, st.pending_count);
	if (exact) assert(st.committed_count
		== f.server_count, "client %d committed %d of %d", client, st.committed_count, f.server_count);
}

fn void run_scenario(ulong seed, LinkProfile peer, LinkProfile upstream, bool exact)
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
	f.connect(4, false, true);
	f.run(200 * lmp::MS);
	int[2] publishers  = { 1, 2 };
	int[3] subscribers = { 1, 3, 4 };
	f.grant_all(publishers[..], subscribers[..]);
	f.run(300 * lmp::MS);
	Rng rng = { seed * 31 + 7 };
	long t  = 300 * lmp::MS;
	for (int i = 0; i < 60; i++)
	{
		t += 5 * lmp::MS + rng.below(10 * lmp::MS);
		f.run(t);
		int publisher = rng.below(2) == 0 ? 1 : 2;
		char[ELEMENT] element;
		for (int k = 0; k < ELEMENT; k++) element[k] = (char)rng.below(256);
		// Force a deterministic mix of accepted and rejected elements.
		element[0] = (char)(i % 4 == 0 ? 0 : i % 4);
		f.publish(publisher, element[..]);
	}
	f.run(t + 2 * lmp::SEC);
	check_subset(f, 1, exact);
	check_subset(f, 3, exact);
	check_subset(f, 4, exact);
	check_subset(f, 2, false);
	assert(f.accepted + f.rejected == 60);
	assert(f.server_count == f.accepted);
	assert(f.states[3].previews > 0 || !exact);
	assert(f.states[3].verdicts_accepted + f.states[3].verdicts_rejected > 0);
}

fn void element_fixture_converges_on_a_clean_network() @test
{
	run_scenario(1, { .delay = 2 * lmp::MS }, { .delay = 40 * lmp::MS }, true);
}

fn void element_fixture_converges_under_duplicate_reorder_and_loss() @test
{
	for (ulong seed = 1; seed <= 8; seed++)
	{
		LinkProfile peer     = { .delay = 1 * lmp::MS, .jitter = 30 * lmp::MS, .loss = 0.2, .duplicate = 0.3 };
		LinkProfile upstream = { .delay = 30 * lmp::MS, .jitter = 20 * lmp::MS, .loss = 0.1 };
		run_scenario(seed, peer, upstream, false);
	}
}

fn void identical_sequences_from_two_publishers_are_distinct() @test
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
	int[2] both = { 1, 2 };
	f.grant_all(both[..], both[..]);
	f.run(100 * lmp::MS);
	char[ELEMENT] x = { 2, 0, 0, 0 };
	char[ELEMENT] y = { 3, 0, 0, 0 };
	assert(f.publish(1, x[..]) == 1);
	assert(f.publish(2, y[..]) == 1);
	f.run(lmp::SEC);
	// Both publishers heard their own verdicts and committed their own elements.
	assert(f.states[1].committed_count == 2 && f.states[2].committed_count == 2);
	assert(f.states[1].verdicts_accepted == 2 && f.states[2].verdicts_accepted == 2);
	assert(f.server_count == 2);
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
	char[ELEMENT] x = { 2, 0, 0, 0 };
	char[ELEMENT + 5] big;
	ulong seq;
	assert(f.clients[1].publish(99, x[..], f.net.now, &seq) == Status.INVALID_STREAM);
	assert(f.clients[1].publish(STREAM, x[..], f.net.now, &seq) == Status.UNAUTHORIZED);
	f.clients[1].subscribe(GROUP, lmp::ROLE_PUBLISH);
	f.run(200 * lmp::MS);
	assert(f.clients[1].publish(STREAM, big[..], f.net.now, &seq) == Status.TOO_LARGE);
	assert(f.clients[1].publish(STREAM, x[:3], f.net.now, &seq) == Status.INVALID);
	assert(f.clients[1].publish(STREAM, x[..], f.net.now, &seq) == Status.OK && seq == 1);
}

fn void peers_cannot_send_authority_verdicts_or_previews_without_a_grant() @test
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
	// A forged verdict from a peer is ignored.
	Msg forged      = lmp::msg(MsgType.VERDICT, STREAM, f.clients[1].session, 1, 1);
	char[1] two     = { 2 };
	char[32] digest = lmp::element_digest(two[..]);
	forged.payload = digest[..];
	int n = lmp::encode(&forged, bytes[..]);
	c.on_receive(1, lmp::CHANNEL_EVENTS, bytes[:n], f.net.now);
	assert(f.states[3].verdicts_accepted == 0 && c.metrics.peer_invalid == 1);
	// A preview without a grant is refused.
	char[ELEMENT] element = { 2, 0, 0, 0 };
	Msg preview           = lmp::msg(MsgType.PREVIEW, 12345, f.clients[1].session, STREAM, 1);
	preview.payload = element[..];
	n = lmp::encode(&preview, bytes[..]);
	c.on_receive(1, lmp::CHANNEL_PREVIEW, bytes[:n], f.net.now);
	assert(c.metrics.unauthorized_previews == 1 && f.states[3].previews == 0);
	// A forged grant from a peer is ignored too.
	Msg grant = lmp::msg(MsgType.GRANT, 5, f.clients[1].session, c.session, GROUP, 1, 1, 30000);
	n = lmp::encode(&grant, bytes[..]);
	c.on_receive(1, lmp::CHANNEL_CONTROL, bytes[:n], f.net.now);
	assert(!c.grant(5));
}