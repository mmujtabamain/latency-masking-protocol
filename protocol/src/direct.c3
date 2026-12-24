module lmp;

import std::core::mem;

// Direct-preview profile mechanics kept in the core: decided operations on stream 2 with no
// baseline or recovery, server-side interest/introduction/grant/coverage commands, and the
// client's operations receiver and link/stream adapters for this profile. The full discovery
// module owns its own policy; this profile's policy is supplied by the embedding application
// through core commands and results.

// ---------------------------------------------------------------------------------------------
// Decided operations (spec 9.8): at most 32 unsettled previews per publisher, once-only
// settlement, accepted previewed operations completed by operation-stream COVERAGE or expiry.

const int OPERATION_LIMIT = 32;

struct OpPending
{
	ulong sequence;
	long deadline;
}

struct OpArriving
{
	ulong sequence;
	long deadline;
}

struct OpPublisher
{
	ulong session;
	OpPending[OPERATION_LIMIT] pending;
	int pending_count;
	OpArriving[OPERATION_LIMIT] arriving;
	int arriving_count;
	ulong settled;
}

struct DirectOperations
{
	OpPublisher[MAX_PUBLISHERS] publishers;
	int publisher_count;
	long shown;
	long duplicates;
	long late;
	long dropped;
	long accepted;
	long rejected;
	long expired;
	long completed_count;
}

fn OpPublisher* DirectOperations.publisher(&self, ulong session, bool create)
{
	for (int i = 0; i < self.publisher_count; i++) if (self.publishers[i].session == session) return &self.publishers[i];
	if (!create || self.publisher_count == MAX_PUBLISHERS) return null;
	OpPublisher* p = &self.publishers[self.publisher_count++];
	*p = { .session = session };
	return p;
}

fn void DirectOperations.remove_publisher(&self, int index)
{
	for (int i = index; i + 1 < self.publisher_count; i++) self.publishers[i] = self.publishers[i + 1];
	self.publisher_count--;
	self.publishers[self.publisher_count] = {};
}

fn int OpPublisher.find_pending(&self, ulong sequence)
{
	for (int i = 0; i < self.pending_count; i++) if (self.pending[i].sequence == sequence) return i;
	return -1;
}

fn void OpPublisher.remove_pending(&self, int index)
{
	for (int i = index; i + 1 < self.pending_count; i++) self.pending[i] = self.pending[i + 1];
	self.pending_count--;
	self.pending[self.pending_count] = {};
}

fn void OpPublisher.insert_pending(&self, ulong sequence, long deadline)
{
	int at = self.pending_count;
	while (at > 0 && self.pending[at - 1].sequence > sequence)
	{
		self.pending[at] = self.pending[at - 1];
		at--;
	}
	self.pending[at] = { .sequence = sequence, .deadline = deadline };
	self.pending_count++;
}

fn void OpPublisher.insert_arriving(&self, ulong sequence, long deadline)
{
	int at = self.arriving_count;
	while (at > 0 && self.arriving[at - 1].sequence > sequence)
	{
		self.arriving[at] = self.arriving[at - 1];
		at--;
	}
	self.arriving[at] = { .sequence = sequence, .deadline = deadline };
	self.arriving_count++;
}

fn void OpPublisher.remove_arriving(&self, int index)
{
	for (int i = index; i + 1 < self.arriving_count; i++) self.arriving[i] = self.arriving[i + 1];
	self.arriving_count--;
	self.arriving[self.arriving_count] = {};
}

fn void DirectOperations.emit_expire(&self, ClientCore* core, ulong publisher, ulong sequence)
{
	self.expired++;
	Event e = { .type = EventType.EXPIRE, .stream = OPERATION_STREAM, .id = { publisher, OPERATION_STREAM, sequence } };
	core.emit(&e);
}

fn void DirectOperations.emit_complete(&self, ClientCore* core, ulong publisher, ulong sequence)
{
	self.completed_count++;
	Event e = { .type = EventType.CHECKPOINT, .stream = OPERATION_STREAM, .id = { publisher, OPERATION_STREAM, sequence } };
	core.emit(&e);
}

fn void DirectOperations.preview(&self, ClientCore* core, ulong publisher, ulong sequence, char[] payload, long now)
{
	if (!sequence || !payload.len) return;
	OpPublisher* p = self.publisher(publisher, true);
	if (!p)
	{
		self.dropped++;
		return;
	}
	if (sequence <= p.settled)
	{
		self.late++;
		return;
	}
	if (p.find_pending(sequence) >= 0)
	{
		self.duplicates++;
		return;
	}
	if (p.pending_count >= OPERATION_LIMIT)
	{
		self.dropped++;
		return;
	}
	self.shown++;
	p.insert_pending(sequence, now + core.config.operation_expiry);
	Event e = { .type = EventType.PREVIEW, .stream = OPERATION_STREAM, .id = { publisher, OPERATION_STREAM, sequence }, .payload = payload };
	core.emit(&e);
}

fn void DirectOperations.decided(&self, ClientCore* core, ulong publisher, ulong sequence, bool accept, long now)
{
	OpPublisher* p = self.publisher(publisher, true);
	if (!p) return;
	if (sequence <= p.settled)
	{
		self.duplicates++;
		return;
	}
	// Anything older was passed over by the server: it will get no decision any more.
	while (p.pending_count && p.pending[0].sequence < sequence)
	{
		ulong old = p.pending[0].sequence;
		p.remove_pending(0);
		self.emit_expire(core, publisher, old);
	}
	int at = p.find_pending(sequence);
	bool previewed;
	if (at >= 0)
	{
		previewed = true;
		p.remove_pending(at);
	}
	p.settled = sequence;
	if (accept)
	{
		self.accepted++;
		if (previewed) p.insert_arriving(sequence, now + core.config.operation_expiry);
	}
	else
	{
		self.rejected++;
	}
	if (accept)
	{
		Event e = { .type = EventType.DELIVER, .stream = OPERATION_STREAM, .id = { publisher, OPERATION_STREAM, sequence },
			.outcome = Outcome.ACCEPTED, .matched = previewed };
		core.emit(&e);
	}
	else
	{
		Event e = { .type = EventType.REJECT, .stream = OPERATION_STREAM, .id = { publisher, OPERATION_STREAM, sequence },
			.outcome = Outcome.REJECTED, .matched = previewed };
		core.emit(&e);
	}
}

fn void DirectOperations.completed(&self, ClientCore* core, ulong publisher, ulong sequence)
{
	OpPublisher* p = self.publisher(publisher, false);
	if (!p) return;
	while (p.arriving_count && p.arriving[0].sequence <= sequence)
	{
		ulong done = p.arriving[0].sequence;
		p.remove_arriving(0);
		self.emit_complete(core, publisher, done);
	}
}

fn void DirectOperations.release(&self, ClientCore* core, ulong publisher)
{
	OpPublisher* p = self.publisher(publisher, false);
	if (!p) return;
	while (p.arriving_count)
	{
		ulong done = p.arriving[0].sequence;
		p.remove_arriving(0);
		self.emit_complete(core, publisher, done);
	}
	while (p.pending_count)
	{
		ulong sequence = p.pending[0].sequence;
		p.remove_pending(0);
		if (sequence > p.settled) p.settled = sequence;
		self.emit_expire(core, publisher, sequence);
	}
}

fn void DirectOperations.release_all(&self, ClientCore* core)
{
	for (int i = 0; i < self.publisher_count; i++) self.release(core, self.publishers[i].session);
}

fn void DirectOperations.forget(&self, ClientCore* core, ulong publisher)
{
	self.release(core, publisher);
	for (int i = 0; i < self.publisher_count; i++)
	{
		if (self.publishers[i].session != publisher) continue;
		self.remove_publisher(i);
		return;
	}
}

fn void DirectOperations.service(&self, ClientCore* core, long now)
{
	for (int i = 0; i < self.publisher_count; i++)
	{
		OpPublisher* p = &self.publishers[i];
		while (p.arriving_count && p.arriving[0].deadline <= now)
		{
			ulong done = p.arriving[0].sequence;
			p.remove_arriving(0);
			self.emit_complete(core, p.session, done);
		}
		while (p.pending_count && p.pending[0].deadline <= now)
		{
			ulong sequence = p.pending[0].sequence;
			p.remove_pending(0);
			if (sequence > p.settled) p.settled = sequence;
			self.emit_expire(core, p.session, sequence);
		}
	}
}

fn int DirectOperations.pending(&self)
{
	int n;
	for (int i = 0; i < self.publisher_count; i++) n += self.publishers[i].pending_count + self.publishers[i].arriving_count;
	return n;
}

// ---------------------------------------------------------------------------------------------
// Direct-preview server additions.

fn bool ServerCore.direct_operations(&self, int slot)
{
	return slot >= 0 && slot < MAX_SESSIONS && self.sessions[slot].used && self.sessions[slot].hello &&
		(self.sessions[slot].mode & MODE_OPERATIONS) != 0 && self.stream(OPERATION_STREAM) != null;
}

fn bool ServerCore.direct_peers(&self, int slot)
{
	return slot >= 0 && slot < MAX_SESSIONS && self.sessions[slot].used && self.sessions[slot].hello &&
		(self.sessions[slot].mode & MODE_PEERS) != 0 && self.sessions[slot].peer_port != 0;
}

fn ulong ServerCore.direct_present(&self, int slot)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used) return 0;
	return 1 | (self.direct_operations(slot) ? PRESENT_OPERATIONS : 0);
}

fn void ServerCore.direct_offer_operations(&self, int slot)
{
	if (!self.direct_operations(slot) || self.sessions[slot].operations_offered) return;
	self.sessions[slot].operations_offered = true;
	StreamRec* s = self.stream(OPERATION_STREAM);
	if (s) self.send_stream_info(slot, s);
}

fn void ServerCore.direct_hello(&self, int slot, Msg* m, long now)
{
	SessionRec* s = &self.sessions[slot];
	bool was_hello = s.hello;
	bool old_operations = was_hello && (s.mode & MODE_OPERATIONS) != 0;
	char old_mode = s.mode;
	s.mode = (char)m.f[0];
	s.peer_port = (ushort)m.f[1];
	ulong caps = m.f[2];
	int out = (int)(caps >> 16 & 0xFF);
	int in = (int)(caps >> 8 & 0xFF);
	int phys = (int)(caps & 0xFF);
	if (out && in && phys)
	{
		s.outgoing_cap = out;
		s.incoming_cap = in;
		s.physical_cap = phys;
	}
	if (!s.outgoing_cap) s.outgoing_cap = 4;
	if (!s.incoming_cap) s.incoming_cap = 4;
	if (!s.physical_cap) s.physical_cap = 8;
	if (was_hello)
	{
		bool new_operations = (s.mode & MODE_OPERATIONS) != 0;
		if (new_operations != old_operations)
		{
			if (new_operations) self.direct_offer_operations(slot);
			Msg player = msg(MsgType.PLAYER, s.id, (ulong)s.player, self.direct_present(slot));
			for (int i = 0; i < MAX_SESSIONS; i++)
			{
				if (!self.sessions[i].used || i == slot || !self.sessions[i].hello) continue;
				self.send(i, &player);
			}
		}
		if (!self.direct_peers(slot))
		{
			for (int i = 0; i < MAX_GRANTS; i++)
			{
				GrantRec* g = &self.grants[i];
				if (g.used && (g.publisher == slot || g.subscriber == slot)) self.revoke(g, 3);
			}
			self.direct_forget_pairs(slot);
		}
		(void)old_mode;
		return;
	}
	s.hello = true;
	self.welcome(slot);
	for (int i = 0; i < self.stream_count; i++)
	{
		StreamRec* st = self.streams[i];
		if (st.id == OPERATION_STREAM)
		{
			if (self.direct_operations(slot)) self.direct_offer_operations(slot);
			continue;
		}
		self.send_stream_info(slot, st);
	}
	ulong generation = self.index.add(slot, s.id, ROLE_PUBLISH);
	Msg sub = msg(MsgType.SUBSCRIPTION, s.id, ROLE_PUBLISH, generation, 0);
	self.send(slot, &sub);
	for (int i = 0; i < self.stream_count; i++) self.sessions[slot].publication_group[i] = s.id;
	for (int i = 0; i < self.stream_count; i++)
	{
		StreamRec* st = self.streams[i];
		if (st.policy != Policy.COVERED) continue;
		Msg timing = msg(MsgType.SERVER_TIMING, st.id, (ulong)self.server_wait, (ulong)self.processing_delay);
		self.send(slot, &timing);
	}
	Msg me = msg(MsgType.PLAYER, s.id, (ulong)s.player, self.direct_present(slot));
	for (int i = 0; i < MAX_SESSIONS; i++)
	{
		if (!self.sessions[i].used || i == slot || !self.sessions[i].hello) continue;
		self.send(i, &me);
		Msg other = msg(MsgType.PLAYER, self.sessions[i].id, (ulong)self.sessions[i].player, self.direct_present(i));
		self.send(slot, &other);
	}
}

fn void ServerCore.direct_forget_pairs(&self, int slot)
{
	self.forget_session_introductions(slot);
	for (int i = 0; i < self.measurement_count;)
	{
		if (self.measurements[i].a == slot || self.measurements[i].b == slot)
		{
			self.measurements[i] = self.measurements[--self.measurement_count];
			self.measurements[self.measurement_count] = {};
			continue;
		}
		i++;
	}
}

fn void ServerCore.direct_disconnect(&self, int slot, long now)
{
	SessionRec* s = &self.sessions[slot];
	ulong id = s.id;
	self.revoke_session(slot, 1);
	self.direct_forget_pairs(slot);
	foreach (sub : self.index.subscribers(id))
	{
		if (sub == slot || !self.sessions[sub].used) continue;
		Msg removed = msg(MsgType.SUBSCRIPTION, id, ROLE_SUBSCRIBE, 0, 2);
		self.send(sub, &removed);
	}
	self.announce(slot, false);
	self.index.remove_session(slot);
	for (int i = 0; i < self.stream_count; i++)
	{
		StreamRec* st = self.streams[i];
		for (int p = 0; p < st.publisher_count; p++)
		{
			if (st.publishers[p].session != slot) continue;
			self.free_cache(&st.publishers[p]);
			st.publishers[p] = st.publishers[--st.publisher_count];
			break;
		}
	}
	self.sessions[slot] = {};
	(void)now;
}

fn void ServerCore.direct_interest(&self, int pub, int sub, bool on, long now)
{
	if (pub < 0 || sub < 0 || pub == sub || pub >= MAX_SESSIONS || sub >= MAX_SESSIONS ||
		!self.sessions[pub].used || !self.sessions[sub].used || !self.sessions[pub].hello || !self.sessions[sub].hello) return;
	ulong group = self.sessions[pub].id;
	if (on)
	{
		if (self.index.generation(sub, group, ROLE_SUBSCRIBE)) return;
		ulong generation = self.index.add(sub, group, ROLE_SUBSCRIBE);
		if (!generation) return;
		Msg m = msg(MsgType.SUBSCRIPTION, group, ROLE_SUBSCRIBE, generation, 0);
		self.send(sub, &m);
		(void)now;
	}
	else
	{
		if (!self.index.remove(sub, group, ROLE_SUBSCRIBE)) return;
		Msg m = msg(MsgType.SUBSCRIPTION, group, ROLE_SUBSCRIBE, 0, 2);
		self.send(sub, &m);
		for (int i = 0; i < MAX_GRANTS; i++)
		{
			GrantRec* g = &self.grants[i];
			if (g.used && g.publisher == pub && g.subscriber == sub) self.revoke(g, 2);
		}
	}
}

fn ulong ServerCore.introduce_direct(&self, int slot, int partner, ulong group, long now)
{
	if (partner < 0 || partner == slot || self.paused || !self.sessions[slot].used || !self.sessions[partner].used ||
		!self.sessions[slot].hello || !self.sessions[partner].hello) return 0;
	if (!self.direct_peers(slot) || !self.direct_peers(partner)) return 0;
	if (!self.index.generation(slot, group, ROLE_PUBLISH) || !self.index.generation(partner, group, ROLE_SUBSCRIBE)) return 0;
	foreach (&i : self.introductions)
	{
		if (i.used && ((i.a == slot && i.b == partner) || (i.a == partner && i.b == slot))) return 0;
	}
	if (self.probes[slot] >= self.config.probe_budget || self.probes[partner] >= self.config.probe_budget)
	{
		self.metrics.declined++;
		return 0;
	}
	Introduction* free_slot = null;
	foreach (&i : self.introductions)
	{
		if (!i.used)
		{
			free_slot = i;
			break;
		}
	}
	if (!free_slot) return 0;
	SessionRec* a = &self.sessions[slot];
	SessionRec* b = &self.sessions[partner];
	*free_slot = { .used = true, .pair = (self.run << 32) | ++self.next_pair, .a = slot, .b = partner,
		.expires = now + self.config.probe_timeout };
	self.probes[slot]++;
	self.probes[partner]++;
	ulong expiry = (ulong)(self.config.probe_timeout / MS);
	Msg to_a = msg(MsgType.INTRODUCTION, free_slot.pair, b.id, b.ipv4, b.peer_port, expiry, a.id < b.id ? 1 : 0);
	Msg to_b = msg(MsgType.INTRODUCTION, free_slot.pair, a.id, a.ipv4, a.peer_port, expiry, b.id < a.id ? 1 : 0);
	self.send(slot, &to_a);
	self.send(partner, &to_b);
	self.metrics.introductions++;
	return free_slot.pair;
}

fn void ServerCore.direct_probe_done(&self, int slot, Msg* m, long now)
{
	Introduction* i = self.introduction(m.f[0]);
	if (!i || (i.a != slot && i.b != slot)) return;
	int other = i.a == slot ? i.b : i.a;
	if (self.sessions[other].id != m.f[1]) return;
	ulong pair = i.pair;
	int a = i.a;
	int b = i.b;
	long rtt = (long)m.f[2];
	bool ok = m.f[3] != 0;
	self.release_introduction(i);
	// Replace any previous measurement for the unordered pair.
	for (int k = 0; k < self.measurement_count;)
	{
		PairMeasurement* pm = &self.measurements[k];
		if ((pm.a == a && pm.b == b) || (pm.a == b && pm.b == a))
		{
			self.measurements[k] = self.measurements[--self.measurement_count];
			self.measurements[self.measurement_count] = {};
			continue;
		}
		k++;
	}
	if (self.measurement_count < MAX_MEASURED_PAIRS)
	{
		PairMeasurement* pm = &self.measurements[self.measurement_count++];
		*pm = { .used = true, .pair = pair, .a = a, .b = b, .rtt = rtt, .ok = ok,
			.expires = now + self.config.stale_measurement };
	}
}

fn void ServerCore.direct_submit(&self, int slot, Msg* m, long now)
{
	SessionRec* s = &self.sessions[slot];
	if (!self.direct_operations(slot) || m.f[0] != s.id || m.f[1] != OPERATION_STREAM || m.f[2] <= s.operation ||
		!m.payload.len || m.payload.len > MAX_OPERATION)
	{
		self.metrics.invalid++;
		return;
	}
	if (s.undecided) self.direct_decide(slot, s.operation, false);
	s.operation = m.f[2];
	s.operation_kind = (int)m.payload[0];
	s.undecided = true;
	if (!self.relay_enabled || self.paused) return;
	Msg r = msg(MsgType.RELAY, s.id, OPERATION_STREAM, s.operation);
	r.payload = m.payload;
	for (int i = 0; i < MAX_SESSIONS; i++)
	{
		if (i == slot || !self.direct_operations(i)) continue;
		if (!(self.sessions[i].mode & MODE_RELAY)) continue;
		if (!self.index.generation(i, s.id, ROLE_SUBSCRIBE)) continue;
		self.send(i, &r);
		self.metrics.relayed++;
	}
	(void)now;
}

fn ulong ServerCore.direct_open(&self, int slot, int kind)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used) return 0;
	SessionRec* s = &self.sessions[slot];
	return s.undecided && s.operation_kind == kind ? s.operation : 0;
}

fn void ServerCore.direct_decide(&self, int slot, ulong operation, bool accept)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used) return;
	SessionRec* p = &self.sessions[slot];
	if (!p.undecided || p.operation != operation) return;
	p.undecided = false;
	Msg m;
	if (accept)
	{
		p.operation_revision++;
		m = msg(MsgType.CANONICAL, p.operation_revision, Outcome.ACCEPTED.ordinal, p.id, OPERATION_STREAM, operation);
		self.metrics.accepted++;
	}
	else
	{
		m = msg(MsgType.REJECT, p.id, OPERATION_STREAM, operation, 0);
		self.metrics.rejected++;
	}
	self.send(slot, &m);
	for (int i = 0; i < MAX_SESSIONS; i++)
	{
		if (i == slot || !self.direct_operations(i)) continue;
		if (!self.index.generation(i, p.id, ROLE_SUBSCRIBE)) continue;
		self.send(i, &m);
	}
}

fn void ServerCore.direct_complete(&self, int slot, ulong operation)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used || !operation) return;
	SessionRec* p = &self.sessions[slot];
	Msg m = msg(MsgType.COVERAGE, OPERATION_STREAM, p.id, operation);
	for (int i = 0; i < MAX_SESSIONS; i++)
	{
		if (i == slot || !self.direct_operations(i)) continue;
		if (!self.index.generation(i, p.id, ROLE_SUBSCRIBE)) continue;
		self.send(i, &m);
	}
}

fn void ServerCore.direct_coverage(&self, int slot, ulong stream, ulong sequence)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used || !self.sessions[slot].hello || !sequence) return;
	StreamRec* st = self.stream(stream);
	if (!st || st.policy != Policy.COVERED)
	{
		self.metrics.invalid++;
		return;
	}
	SessionRec* p = &self.sessions[slot];
	Msg m = msg(MsgType.COVERAGE, stream, p.id, sequence);
	foreach (sub : self.index.subscribers(p.id))
	{
		self.send(sub, &m);
		self.metrics.coverage++;
	}
}

fn void ServerCore.direct_on_receive(&self, int slot, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.HELLO:
			self.direct_hello(slot, m, now);
		case MsgType.RTT_REPORT:
			self.sessions[slot].rtt = (long)m.f[0];
		case MsgType.PROBE_DONE:
			self.direct_probe_done(slot, m, now);
		case MsgType.SUBMIT:
			self.direct_submit(slot, m, now);
		case MsgType.RENEW:
			for (int i = 0; i < m.list_len; i++) self.renew(slot, m.list[i], now);
		case MsgType.RELEASE:
			self.release_grant(slot, m.f[0], now);
		case MsgType.REPORT:
			// Per-route aggregates are informational for the server.
			break;
		default:
			self.metrics.invalid++;
	}
}

fn void ServerCore.direct_service(&self, long now)
{
	if (self.paused)
	{
		for (int i = 0; i < MAX_GRANTS; i++)
		{
			GrantRec* g = &self.grants[i];
			if (g.used) self.revoke(g, 3);
		}
		foreach (&i : self.introductions) if (i.used) self.release_introduction(i);
		self.measurement_count = 0;
		return;
	}
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (g.used && g.lease_until <= now) self.revoke(g, 5);
	}
	foreach (&i : self.introductions)
	{
		if (i.used && i.expires <= now) self.release_introduction(i);
	}
	for (int i = 0; i < self.measurement_count;)
	{
		if (self.measurements[i].expires <= now)
		{
			self.measurements[i] = self.measurements[--self.measurement_count];
			self.measurements[self.measurement_count] = {};
			continue;
		}
		i++;
	}
}

// ---------------------------------------------------------------------------------------------
// Direct-preview client additions.

fn bool ClientCore.direct_peers_enabled(&self) => (self.mode & MODE_PEERS) != 0 && self.peer_port != 0;

fn void ClientCore.send_direct_hello(&self)
{
	bool peers = self.direct_peers_enabled();
	char bits = peers ? self.mode : (char)(self.mode & ~(MODE_PEERS | MODE_MESH | MODE_RANDOM));
	ushort port = peers ? self.peer_port : 0;
	ulong caps = (ulong)(self.config.outgoing_cap & 0xFF) << 16 | (ulong)(self.config.incoming_cap & 0xFF) << 8 |
		(ulong)(self.config.physical_cap & 0xFF);
	Msg hello = msg(MsgType.HELLO, (ulong)bits, port, caps);
	(void)self.send(UPSTREAM, &hello);
}

fn void ClientCore.direct_set_mode(&self, char bits, ushort port, long now)
{
	char old_mode = self.mode;
	if ((bits & MODE_PEERS) == 0)
	{
		foreach (&g : self.grants) *g = {};
		foreach (&i : self.intros) *i = {};
		foreach (&l : self.links) if (l.used) self.hangup(l);
	}
	if ((bits & (MODE_PEERS | MODE_RELAY)) == 0 || (bits & MODE_PEERS) != (old_mode & MODE_PEERS))
	{
		foreach (&s : self.streams) if (s.used && s.covered) s.covered.clear();
	}
	if ((bits & MODE_OPERATIONS) == 0) self.ops.release_all(self);
	self.mode = bits;
	if (port != 0) self.peer_port = port;
	self.links_enabled = self.direct_peers_enabled();
	if (self.welcomed) self.send_direct_hello();
	(void)now;
}

fn void ClientCore.direct_peer_opened(&self, int link, ulong pair, uint ipv4, ushort port, long now)
{
	if (!self.config.direct_preview) return;
	Link* l = self.link_by_conn(link);
	if (!l)
	{
		foreach (&slot : self.links)
		{
			if (slot.used) continue;
			l = slot;
			break;
		}
	}
	if (!l) return;
	*l = { .used = true, .conn = link, .since = now, .rtt = -1, .last_used = now };
	if (pair)
	{
		IntroRec* i = self.intro(pair);
		if (i)
		{
			l.pair = i.pair;
			l.session = i.partner;
		}
	}
	else
	{
		foreach (&i : self.intros)
		{
			if (i.used && i.expires > now && i.ipv4 == ipv4 && i.port == port)
			{
				l.pair = i.pair;
				l.session = i.partner;
			}
		}
	}
	self.send_hello(l);
}

fn void ClientCore.direct_on_introduction(&self, Msg* m, long now)
{
	if (!m.f[0] || !m.f[4] || !self.direct_peers_enabled()) return;
	ulong partner = m.f[1];
	IntroRec* slot = self.intro(m.f[0]);
	if (!slot)
	{
		foreach (&i : self.intros)
		{
			if (!i.used || i.expires <= now)
			{
				slot = i;
				break;
			}
		}
	}
	if (!slot) return;
	*slot = { .used = true, .pair = m.f[0], .partner = partner, .ipv4 = (uint)m.f[2], .port = (ushort)m.f[3],
		.expires = now + (long)m.f[4] * MS, .initiator = m.f[5] != 0 };
	Link* existing = self.link_to(partner);
	if (existing)
	{
		existing.pair = slot.pair;
		if (slot.initiator) self.start_probe(existing, now);
		return;
	}
	if (slot.initiator && self.dial_count < self.dials.len && self.link_count() < self.config.physical_cap + self.config.probe_budget)
	{
		self.dials[self.dial_count++] = { .pair = slot.pair, .partner = partner, .ipv4 = slot.ipv4, .port = slot.port };
		slot.dialed = true;
	}
}

fn void ClientCore.direct_on_subscription(&self, Msg* m, long now)
{
	ulong group = m.f[0];
	char role = (char)m.f[1];
	ulong generation = m.f[2];
	if (m.f[3] != 0)
	{
		if (role == ROLE_SUBSCRIBE)
		{
			Subscription* sub = self.subscription(group, ROLE_SUBSCRIBE);
			if (sub) *sub = {};
			self.ops.release(self, group);
			self.discard_publisher(group);
			foreach (&g : self.grants)
			{
				if (g.used && g.subscriber == self.session && g.group == group) *g = {};
			}
		}
		return;
	}
	if (role == ROLE_PUBLISH)
	{
		foreach (&s : self.subscriptions) if (s.active && s.role == ROLE_PUBLISH) *s = {};
		Subscription* sub = self.subscription(group, ROLE_PUBLISH);
		if (!sub)
		{
			foreach (&s : self.subscriptions)
			{
				if (s.active) continue;
				sub = s;
				break;
			}
		}
		if (!sub) return;
		*sub = { .group = group, .role = role, .generation = generation, .active = true };
	}
	else
	{
		Subscription* sub = self.subscription(group, ROLE_SUBSCRIBE);
		if (!sub)
		{
			foreach (&s : self.subscriptions)
			{
				if (s.active) continue;
				sub = s;
				break;
			}
		}
		if (!sub) return;
		*sub = { .group = group, .role = role, .generation = generation, .active = true };
		foreach (&st : self.streams)
		{
			if (st.used && st.covered) (void)st.covered.publisher(group, true);
		}
	}
	(void)now;
}

fn ClientStream* ClientCore.alloc_stream(&self, ulong id, Policy policy, int payload_bound)
{
	ClientStream* s = self.stream(id);
	if (s) return s;
	foreach (&slot : self.streams)
	{
		if (slot.used) continue;
		s = slot;
		break;
	}
	if (!s) return null;
	*s = { .used = true, .id = id, .policy = policy, .payload_bound = payload_bound };
	return s;
}

fn void ClientCore.direct_on_stream(&self, Msg* m, long now)
{
	ulong id = m.f[0];
	if (!id || m.f[1] > Policy.COVERED.ordinal) return;
	Policy policy = (Policy)m.f[1];
	int bound = (int)m.f[2];
	if (bound <= 0 || bound > MAX_PAYLOAD) return;
	ClientStream* s = self.alloc_stream(id, policy, bound);
	if (!s) return;
	s.payload_bound = bound;
	s.policy = policy;
	if (id == OPERATION_STREAM)
	{
		if (policy != Policy.SPECULATIVE) return;
		s.group_count = 0;
		self.operations_offered = true;
		return;
	}
	if (!s.rx && !s.covered)
	{
		Sink sink = { &client_sink, self };
		if (s.policy == Policy.COVERED)
		{
			s.covered = mem::new(CoveredRx);
			s.covered.init(id, self.config.expiry_initial, sink, covered_element_size(id));
			s.covered.direct = true;
		}
		else
		{
			s.rx = mem::new(StreamRx);
			s.rx.init(id, s.policy, self.config.expiry_initial, &self.budget, sink);
		}
	}
	else if (s.covered && self.config.direct_preview)
	{
		s.covered.direct = true;
		if (!s.covered.element) s.covered.element = covered_element_size(id);
	}
	s.group_count = m.list_len;
	for (int i = 0; i < m.list_len; i++) s.groups[i] = m.list[i];
	(void)now;
}

fn void ClientCore.direct_on_coverage(&self, Msg* m, long now)
{
	if (m.f[0] == OPERATION_STREAM)
	{
		if (m.f[1] != self.session) self.ops.completed(self, m.f[1], m.f[2]);
		return;
	}
	ClientStream* s = self.stream(m.f[0]);
	if (!s || !s.covered) return;
	CoveredPublisher* p = s.covered.publisher(m.f[1], false);
	if (!p || m.f[2] <= p.coverage) return;
	self.metrics.coverage_received++;
	s.covered.on_checkpoint(m.f[1], m.f[2], now);
}

fn void ClientCore.direct_on_canonical(&self, Msg* m, long now)
{
	OpId id = { m.f[2], m.f[3], m.f[4] };
	if (id.stream == OPERATION_STREAM && id.session != self.session) self.ops.decided(self, id.session, id.sequence, true, now);
}

fn void ClientCore.direct_on_reject(&self, Msg* m, long now)
{
	OpId id = { m.f[0], m.f[1], m.f[2] };
	if (id.stream == OPERATION_STREAM && id.session != self.session) self.ops.decided(self, id.session, id.sequence, false, now);
}

fn void ClientCore.direct_on_receive(&self, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.WELCOME:
			self.session = m.f[0];
			self.player = (int)m.f[1];
			self.observed_ipv4 = (uint)m.f[2];
			self.welcomed = true;
		case MsgType.SUBSCRIPTION:
			self.direct_on_subscription(m, now);
		case MsgType.STREAM:
			self.direct_on_stream(m, now);
		case MsgType.COVERAGE:
			self.direct_on_coverage(m, now);
		case MsgType.CANONICAL:
			self.direct_on_canonical(m, now);
		case MsgType.REJECT:
			self.direct_on_reject(m, now);
		case MsgType.GRANT:
			self.on_grant(m, now);
		case MsgType.GRANT_TRANSFER:
			ClientGrant* g = self.grant(m.f[0]);
			if (g)
			{
				self.remember_revoked(g.id, now);
				g.id = m.f[1];
				g.group = m.f[2];
				g.publisher_generation = m.f[3];
				if (g.subscriber == self.session)
				{
					g.subscriber_generation = self.generation(g.group, ROLE_SUBSCRIBE);
					self.metrics.transfers++;
					if (g.last_preview) g.off_since = g.last_preview;
				}
			}
		case MsgType.REVOKE:
			ClientGrant* g = self.grant(m.f[0]);
			if (g)
			{
				self.remember_revoked(g.id, now);
				self.forget_grant(g, now);
			}
		case MsgType.SERVER_TIMING:
			ClientStream* s = self.stream(m.f[0]);
			if (s)
			{
				s.server_wait = (long)m.f[1];
				s.processing_delay = (long)m.f[2];
			}
		case MsgType.RELAY:
			self.direct_on_relay(m, now);
		case MsgType.PLAYER:
			self.bind_player(m.f[0], (int)m.f[1], m.f[2]);
		case MsgType.PEER_TIMING:
			self.metrics.upstream_invalid++;
		case MsgType.INTRODUCTION:
			self.direct_on_introduction(m, now);
		default:
			self.metrics.upstream_invalid++;
	}
}

fn ClientGrant* ClientCore.direct_authorize_route(&self, int conn, ulong grant, ulong publisher)
{
	ClientGrant* g = self.grant(grant);
	if (!g || g.subscriber != self.session || g.publisher != publisher) return null;
	if (self.peer_conn(publisher) != conn) return null;
	if (self.generation(g.group, ROLE_SUBSCRIBE) != g.subscriber_generation) return null;
	return g;
}

fn void ClientCore.note_preview_route(&self, ClientGrant* route, long now)
{
	if (route.off_since)
	{
		long off = now - route.off_since;
		self.metrics.transfer_off_sum += off;
		self.metrics.transfer_off_count++;
		if (off > self.metrics.transfer_off_max) self.metrics.transfer_off_max = off;
		route.off_since = 0;
	}
	route.last_preview = now;
}

fn void ClientCore.direct_on_peer_message(&self, int conn, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.PREVIEW:
			OpId id = { m.f[1], m.f[2], m.f[3] };
			if (id.stream == OPERATION_STREAM)
			{
				ClientGrant* route = self.direct_authorize_route(conn, m.f[0], id.session);
				if (!route)
				{
					if (self.recently_revoked(m.f[0], now))
					{
						self.metrics.stale_previews++;
					}
					else
					{
						self.metrics.unauthorized_previews++;
					}
					return;
				}
				Link* l = self.link_by_conn(conn);
				if (l) l.last_used = now;
				bool valid = m.flags == 0 && m.payload.len > 0 && m.payload.len <= MAX_OPERATION;
				if (!valid)
				{
					self.metrics.peer_invalid++;
				}
				else if ((self.mode & MODE_OPERATIONS) != 0)
				{
					self.ops.preview(self, id.session, id.sequence, m.payload, now);
				}
				self.note_preview_route(route, now);
				return;
			}
			ClientStream* s = self.stream(id.stream);
			if (!s || s.policy != Policy.COVERED)
			{
				self.metrics.peer_invalid++;
				return;
			}
			ClientGrant* route = self.authorize_preview(conn, m.f[0], id.session, s);
			if (!route)
			{
				if (self.recently_revoked(m.f[0], now))
				{
					self.metrics.stale_previews++;
				}
				else
				{
					self.metrics.unauthorized_previews++;
				}
				return;
			}
			if (!s.covered)
			{
				self.metrics.peer_invalid++;
				return;
			}
			if (!(m.flags & 0x80))
			{
				self.metrics.unauthorized_previews++;
				return;
			}
			int element = m.flags & 0x7F;
			if (element <= 0 || !m.payload.len || m.payload.len % element != 0 ||
				(s.covered.element && element != s.covered.element) || m.payload.len > s.payload_bound)
			{
				self.metrics.peer_invalid++;
				return;
			}
			Link* l = self.link_by_conn(conn);
			if (l) l.last_used = now;
			self.note_preview_route(route, now);
			(void)s.covered.on_batch(id.session, id.sequence, element, m.payload, now);
		case MsgType.PEER_HELLO:
		case MsgType.PROBE:
		case MsgType.PROBE_REPLY:
			self.on_peer_record(conn, m, now);
		case MsgType.REPORT:
			return;
		default:
			self.metrics.peer_invalid++;
	}
}

fn void ClientCore.direct_on_relay(&self, Msg* m, long now)
{
	if (m.f[1] == OPERATION_STREAM)
	{
		ulong publisher = m.f[0];
		if (publisher == self.session || !self.subscription(publisher, ROLE_SUBSCRIBE))
		{
			self.metrics.peer_invalid++;
			return;
		}
		if (m.flags != 0 || !m.payload.len || m.payload.len > MAX_OPERATION)
		{
			self.metrics.peer_invalid++;
			return;
		}
		if ((self.mode & MODE_OPERATIONS) != 0) self.ops.preview(self, publisher, m.f[2], m.payload, now);
		self.metrics.relayed_received++;
		return;
	}
	ClientStream* s = self.stream(m.f[1]);
	if (!s || s.policy != Policy.COVERED || !s.covered || m.f[0] == self.session ||
		!self.subscription(m.f[0], ROLE_SUBSCRIBE) || !(m.flags & 0x80))
	{
		self.metrics.peer_invalid++;
		return;
	}
	int element = m.flags & 0x7F;
	if (element <= 0 || !m.payload.len || m.payload.len % element != 0 ||
		(s.covered.element && element != s.covered.element) || m.payload.len > s.payload_bound)
	{
		self.metrics.peer_invalid++;
		return;
	}
	self.metrics.relayed_received++;
	(void)s.covered.on_batch(m.f[0], m.f[2], element, m.payload, now);
	CoveredPublisher* p = s.covered.publisher(m.f[0], true);
	if (p) p.last_relayed = now;
	(void)now;
}

fn ulong ClientCore.direct_submit(&self, char[] payload, long now)
{
	if (!payload.len || payload.len > MAX_OPERATION) return 0;
	if (!self.config.direct_preview || !self.operations_offered || (self.mode & MODE_OPERATIONS) == 0) return 0;
	if (self.outbox.space() < 1) return 0;
	ulong sequence = ++self.operation_sequence;
	Msg submit = msg(MsgType.SUBMIT, self.session, OPERATION_STREAM, sequence);
	submit.payload = payload;
	if (!self.send(UPSTREAM, &submit)) return 0;
	ulong group = self.publication_group(OPERATION_STREAM);
	if (!group) group = self.publication_group(MOVEMENT_STREAM);
	Msg preview = msg(MsgType.PREVIEW, 0, self.session, OPERATION_STREAM, sequence);
	preview.payload = payload;
	foreach (&g : self.grants)
	{
		if (!g.used || g.publisher != self.session || g.group != group) continue;
		Binding* b = null;
		foreach (&binding : self.bindings) if (binding.session == g.subscriber) b = binding;
		if (!b || !b.operations) continue;
		Link* l = self.link_to(g.subscriber);
		if (!l) continue;
		preview.f[0] = g.id;
		if (self.outbox.space() < 1 || !self.send(l.conn, &preview)) continue;
		l.last_used = now;
		self.metrics.previews_sent++;
	}
	return sequence;
}

fn int ClientCore.direct_publish_covered(&self, ulong stream, ulong newest, char[] element, long now)
{
	if (!newest) return 0;
	ClientStream* s = self.stream(stream);
	if (!s || s.policy != Policy.COVERED || !s.covered) return 0;
	if (!element.len || element.len > COVERED_ELEMENT) return 0;
	int size = (int)element.len;
	if (s.covered.element && size != s.covered.element) return 0;
	if (size > s.payload_bound) return 0;
	int limit = s.payload_bound / size;
	if (limit > 3) limit = 3;
	if (limit <= 0) return 0;
	if (s.recent_count && s.recent_element != size) s.recent_count = 0;
	s.recent_element = size;
	if (s.recent_count >= limit)
	{
		for (int i = 1; i < s.recent_count; i++) s.recent[(i - 1) * size:size] = s.recent[i * size:size];
		s.recent_count--;
	}
	s.recent[s.recent_count * size:size] = element[..];
	s.recent_count++;
	ulong group = self.publication_group(stream);
	if (!group) return 0;
	char[MAX_PAYLOAD] batch;
	int total;
	for (int i = 0; i < s.recent_count; i++)
	{
		batch[total:size] = s.recent[i * size:size];
		total += size;
	}
	Msg preview = msg(MsgType.PREVIEW, 0, self.session, stream, newest);
	preview.flags = (char)(0x80 | size);
	preview.payload = batch[:total];
	int sent;
	foreach (&g : self.grants)
	{
		if (!g.used || g.publisher != self.session || g.group != group) continue;
		Link* l = self.link_to(g.subscriber);
		if (!l) continue;
		preview.f[0] = g.id;
		if (!self.send(l.conn, &preview)) continue;
		l.last_used = now;
		self.metrics.previews_sent++;
		sent++;
	}
	return sent;
}

fn void ClientCore.direct_service(&self, long now)
{
	// Leases are renewed in one batch per connection (shared with the full profile).
	if (now >= self.next_renew)
	{
		self.next_renew = now + self.config.lease_renew;
		Msg renew = msg(MsgType.RENEW);
		foreach (&g : self.grants)
		{
			if (!g.used) continue;
			if (renew.list_len == MAX_LIST)
			{
				self.send(UPSTREAM, &renew);
				renew.list_len = 0;
			}
			renew.list[renew.list_len++] = g.id;
		}
		if (renew.list_len) self.send(UPSTREAM, &renew);
	}
	if (self.welcomed && self.server_rtt > 0 && now >= self.next_rtt_report)
	{
		self.next_rtt_report = now + SEC;
		ulong rtt = self.server_rtt > 0xFFFF_FFFF ? 0xFFFF_FFFF : (ulong)self.server_rtt;
		Msg report = msg(MsgType.RTT_REPORT, rtt);
		self.send(UPSTREAM, &report);
	}
	self.service_links(now);
	foreach (&l : self.links)
	{
		if (!l.used) continue;
		bool used = l.probing;
		foreach (&g : self.grants) if (g.used && (g.publisher == l.session || g.subscriber == l.session)) used = true;
		if (!used && now - l.last_used > self.config.idle_demote) self.hangup(l);
	}
}
