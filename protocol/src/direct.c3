module lmp;

// Direct-preview profile mechanics kept in the core: server-side interest, introduction, probe
// measurement, grant and coverage commands, and the client's direct hello/mode and peer-link
// adapters. Element streams, verdicts and coverage are shared with the full discovery profile.

// ---------------------------------------------------------------------------------------------
// Direct-preview server additions.

fn bool ServerCore.direct_peers(&self, int slot)
{
	return slot >= 0 && slot < MAX_SESSIONS && self.sessions[slot].used && self.sessions[slot].hello
		&& (self.sessions[slot].mode & MODE_PEERS) != 0
		&& self.sessions[slot].peer_port != 0;
}

fn void ServerCore.direct_hello(&self, int slot, Msg* m, long now)
{
	SessionRec* s  = &self.sessions[slot];
	bool was_hello = s.hello;
	s.mode = (char)m.f[0];
	s.peer_port = (ushort)m.f[1];
	ulong caps = m.f[2];
	int out    = (int)(caps >> 16 & 0xFF);
	int in     = (int)(caps >> 8 & 0xFF);
	int phys   = (int)(caps & 0xFF);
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
		if (!self.direct_peers(slot))
		{
			for (int i = 0; i < MAX_GRANTS; i++)
			{
				GrantRec* g = &self.grants[i];
				if (g.used && (g.publisher == slot || g.subscriber == slot)) self.revoke(g, 3);
			}
			self.direct_forget_pairs(slot);
		}
		return;
	}
	s.hello = true;
	self.welcome(slot);
	for (int i = 0; i < self.stream_count; i++) self.send_stream_info(slot, self.streams[i]);
	ulong generation = self.index.add(slot, s.id, ROLE_PUBLISH);
	Msg sub          = msg(MsgType.SUBSCRIPTION, s.id, ROLE_PUBLISH, generation, 0);
	self.send(slot, &sub);
	for (int i = 0; i < self.stream_count; i++)
	{
		self.sessions[slot].publication_group[i] = s.id;
		StreamRec* st = self.streams[i];
		Msg timing    = msg(MsgType.SERVER_TIMING, st.id, (ulong)self.server_wait, (ulong)self.processing_delay);
		self.send(slot, &timing);
	}
	self.announce(slot, true);
	(void)now;
}

fn void ServerCore.direct_forget_pairs(&self, int slot)
{
	self.forget_session_introductions(slot);
	self.forget_measurements(slot);
}

fn void ServerCore.interest(&self, int pub, int sub, bool on, long now)
{
	if (pub < 0 || sub < 0 || pub == sub || pub >= MAX_SESSIONS || sub >= MAX_SESSIONS || !self.sessions[pub].used
		|| !self.sessions[sub].used
		|| !self.sessions[pub].hello
		|| !self.sessions[sub].hello) return;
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
	if (partner < 0 || partner == slot || self.paused || !self.sessions[slot].used || !self.sessions[partner].used
		|| !self.sessions[slot].hello
		|| !self.sessions[partner].hello) return 0;
	if (!self.direct_peers(slot) || !self.direct_peers(partner)) return 0;
	if (!self.index.generation(
		slot,
		group,
		ROLE_PUBLISH
	) || !self.index.generation(partner, group, ROLE_SUBSCRIBE)) return 0;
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
	*free_slot = {
		.used = true,
		.pair = (self.run << 32) | ++self.next_pair,
		.a = slot,
		.b = partner,
		.expires = now + self.config.probe_timeout
	};
	self.probes[slot]++;
	self.probes[partner]++;
	ulong expiry = (ulong)(self.config.probe_timeout / MS);
	Msg to_a     = msg(MsgType.INTRODUCTION, free_slot.pair, b.id, b.ipv4, b.peer_port, expiry, a.id < b.id ? 1 : 0);
	Msg to_b     = msg(MsgType.INTRODUCTION, free_slot.pair, a.id, a.ipv4, a.peer_port, expiry, b.id < a.id ? 1 : 0);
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
	int a      = i.a;
	int b      = i.b;
	long rtt   = (long)m.f[2];
	bool ok    = m.f[3] != 0;
	self.release_introduction(i);
	// Replace any previous measurement for the unordered pair.
	for (int k = 0; k < self.measurement_count;)
	{
		PairMeasurement* pm = &self.measurements[k];
		if ((pm.a == a && pm.b == b) || (pm.a == b && pm.b == a))
		{
			self.measurements[k] = self.measurements[--self.measurement_count];
			self.measurements[self.measurement_count] = { };
			continue;
		}
		k++;
	}
	if (self.measurement_count < MAX_MEASURED_PAIRS)
	{
		PairMeasurement* pm = &self.measurements[self.measurement_count++];
		*pm = {
			.used = true,
			.pair = pair,
			.a = a,
			.b = b,
			.rtt = rtt,
			.ok = ok,
			.expires = now + self.config.stale_measurement
		};
	}
}

// ---------------------------------------------------------------------------------------------
// Direct-preview client additions.

fn bool ClientCore.direct_peers_enabled(&self) => (self.mode & MODE_PEERS) != 0 && self.peer_port != 0;

fn void ClientCore.send_direct_hello(&self)
{
	bool peers  = self.direct_peers_enabled();
	char bits   = peers ? self.mode : (char)(self.mode & ~(MODE_PEERS | MODE_MESH | MODE_RANDOM));
	ushort port = peers ? self.peer_port : 0;
	ulong caps  = (ulong)(self.config.outgoing_cap & 0xFF) << 16 | (ulong)(self.config.incoming_cap & 0xFF) << 8
		| (ulong)(self.config.physical_cap & 0xFF);
	Msg hello   = msg(MsgType.HELLO, (ulong)bits, port, caps);
	(void)self.send(UPSTREAM, &hello);
}

fn void ClientCore.direct_set_mode(&self, char bits, ushort port, long now)
{
	char old_mode = self.mode;
	if ((bits & MODE_PEERS) == 0)
	{
		foreach (&g : self.grants)
		{
			if (!g.used) continue;
			self.emit_revoke(g, 3, now);
			*g = { };
		}
		foreach (&i : self.intros) *i = { };
		foreach (&l : self.links) if (l.used) self.hangup(l);
	}
	if ((bits & (MODE_PEERS | MODE_RELAY)) == 0 || (bits & MODE_PEERS) != (old_mode & MODE_PEERS))
	{
		foreach (&s : self.streams) if (s.used && s.rx) s.rx.free();
	}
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
	ulong partner  = m.f[1];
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
	*slot = {
		.used = true,
		.pair = m.f[0],
		.partner = partner,
		.ipv4 = (uint)m.f[2],
		.port = (ushort)m.f[3],
		.expires = now + (long)m.f[4] * MS,
		.initiator = m.f[5] != 0
	};
	Link* existing = self.link_to(partner);
	if (existing)
	{
		existing.pair = slot.pair;
		if (slot.initiator) self.start_probe(existing, now);
		return;
	}
	if (slot.initiator && self.dial_count < self.dials.len
		&& self.link_count() < self.config.physical_cap + self.config.probe_budget)
	{
		self.dials[self.dial_count++] = { .pair = slot.pair, .partner = partner, .ipv4 = slot.ipv4, .port = slot.port };
		slot.dialed = true;
	}
}