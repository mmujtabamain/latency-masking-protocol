module lmp;

// Shared client-side peer-link mechanics: physical link records, server introductions, dial and
// hangup requests, the PEER_HELLO handshake and RTT probes. Profiles (the full discovery module
// or a direct-preview policy driver) decide which pairs to pursue and what to do with the
// results; the wire mechanics and state machines live here so no profile reimplements them.

const int MAX_LINKS = 40;
const int PROBES = 3;
const long HELLO_TIMEOUT = 3 * SEC;

// A physical connection the adapter should open (to ipv4:port, host byte order).
struct Dial
{
	ulong pair;
	ulong partner;
	uint ipv4;
	ushort port;
}

struct Link
{
	bool used;
	ulong session;       // partner, once known
	int conn;
	ulong pair;
	bool outbound;
	bool hello_sent;
	bool ready;
	long since;
	bool probing;
	int probes_sent;
	long next_probe;
	long probe_deadline;
	ulong[PROBES] nonces;
	long[PROBES] sent_at;
	long[PROBES] samples;
	int replies;
	long rtt;
	long last_used;
}

struct IntroRec
{
	bool used;
	ulong pair;
	ulong partner;
	uint ipv4;
	ushort port;
	long expires;
	bool initiator;
	bool dialed;
}

alias ClientProfileMessageFn = fn void(void* context, ClientCore* core, Msg* m, long now);
alias ClientProfileServiceFn = fn void(void* context, ClientCore* core, long now);
alias ClientProfileEventFn = fn void(void* context, ClientCore* core, Event* e);
alias ClientProfileGrantFn = fn void(void* context, ClientCore* core, ClientGrant* g, long now);
alias ClientProfileGrantGoneFn = fn void(void* context, ClientCore* core, ulong subscriber, long now);
alias ClientProfileSessionFn = fn void(void* context, ClientCore* core, ulong session, long now);
alias ClientProfileSessionSimpleFn = fn void(void* context, ClientCore* core, ulong session);
alias ClientProfilePeerLostFn = fn void(void* context, ClientCore* core, ulong session, bool graceful, bool had_link);
alias ClientProfileReportFn = fn void(void* context, ClientCore* core, ClientGrant* g, long eligible, long mean_lead, long useful, long now);
alias ClientProfileLinkFn = fn void(void* context, ClientCore* core, Link* l, long now);
alias ClientProfileLinkRttFn = fn void(void* context, ClientCore* core, Link* l, long rtt, long now);
alias ClientProfileProbeFn = fn void(void* context, ClientCore* core, Link* l, bool ok, long now);
alias ClientProfileIntroFn = fn void(void* context, ClientCore* core, ulong pair, ulong partner, bool known, long now);
alias ClientProfileIntroDeclinedFn = fn void(void* context, ClientCore* core, ulong partner, long now);
alias ClientProfileTimingFn = fn void(void* context, ClientCore* core, ulong session, ulong rtt, long now);
alias ClientProfileMembershipFn = fn void(void* context, ClientCore* core);
alias ClientProfileMoveFn = fn void(void* context, ClientCore* core, ulong from, ulong to);
alias ClientProfilePeerRejectFn = fn void(void* context, ClientCore* core);

// Profile hook boundary. A profile that installs `on_service` is responsible for calling
// ClientCore.service_links at the point in its tick where link timeouts and probe sends belong;
// without a profile the core services links itself.
struct ClientProfile
{
	void* context;
	ClientProfileMessageFn on_message;
	ClientProfileServiceFn on_pre_service;
	ClientProfileServiceFn on_service;
	ClientProfileEventFn on_event;
	ClientProfileGrantFn on_grant;
	ClientProfileGrantGoneFn on_grant_gone;
	ClientProfileSessionSimpleFn on_session_forgotten;
	ClientProfilePeerLostFn on_peer_lost;
	ClientProfileReportFn on_report;
	ClientProfileLinkFn on_peer_ready;
	ClientProfileProbeFn on_probe_result;
	ClientProfileLinkFn on_hello_timeout;
	ClientProfilePeerRejectFn on_hello_rejected;
	ClientProfilePeerRejectFn on_peer_refused;
	ClientProfileLinkRttFn on_link_rtt;
	ClientProfileIntroFn on_introduction;
	ClientProfileIntroDeclinedFn on_introduction_declined;
	ClientProfileTimingFn on_peer_timing;
	ClientProfileMembershipFn on_membership;
	ClientProfileMoveFn on_publication_moved;
	ClientProfileSessionFn on_dial_failed;
}

fn Link* ClientCore.link_by_conn(&self, int conn)
{
	foreach (&l : self.links) if (l.used && l.conn == conn) return l;
	return null;
}

fn Link* ClientCore.link_to(&self, ulong session)
{
	foreach (&l : self.links) if (l.used && l.ready && l.session == session) return l;
	return null;
}

fn int ClientCore.link_count(&self)
{
	int n;
	foreach (&l : self.links) if (l.used) n++;
	return n;
}

fn IntroRec* ClientCore.intro(&self, ulong pair)
{
	foreach (&i : self.intros) if (i.used && i.pair == pair) return i;
	return null;
}

fn Dial* ClientCore.next_dial(&self)
{
	if (!self.dial_count) return null;
	self.current_dial = self.dials[0];
	for (int i = 1; i < self.dial_count; i++) self.dials[i - 1] = self.dials[i];
	self.dial_count--;
	return &self.current_dial;
}

fn void ClientCore.dialed(&self, Dial* dial, int conn, long now)
{
	if (conn < 0)
	{
		if (self.profile.on_dial_failed) self.profile.on_dial_failed(self.profile.context, self, dial.partner, now);
		return;
	}
	foreach (&l : self.links)
	{
		if (l.used) continue;
		*l = { .used = true, .conn = conn, .pair = dial.pair, .session = dial.partner, .outbound = true, .since = now, .rtt = -1 };
		return;
	}
}

fn int ClientCore.next_hangup(&self)
{
	if (!self.hangup_count) return 0;
	int conn = self.hangups[0];
	for (int i = 1; i < self.hangup_count; i++) self.hangups[i - 1] = self.hangups[i];
	self.hangup_count--;
	return conn;
}

fn void ClientCore.hangup(&self, Link* l)
{
	if (self.hangup_count < self.hangups.len) self.hangups[self.hangup_count++] = l.conn;
	*l = {};
}

fn void ClientCore.send_hello(&self, Link* l)
{
	if (l.hello_sent || !l.pair) return;
	IntroRec* i = self.intro(l.pair);
	if (!i) return;
	Msg hello = msg(MsgType.PEER_HELLO, l.pair, self.session, i.partner, 0);
	if (self.send(l.conn, &hello)) l.hello_sent = true;
}

// A physical peer connection completed. Peer links use their own connect data, so a stray
// server-protocol connection is refused; nothing flows before a valid Peer hello.
fn bool ClientCore.on_peer_connected(&self, int conn, uint data, uint ipv4, ushort port, long now)
{
	if (!self.links_enabled)
	{
		if (self.profile.on_peer_refused) self.profile.on_peer_refused(self.profile.context, self);
		return false;
	}
	Link* l = self.link_by_conn(conn);
	if (!l)
	{
		if (data != PEER_VERSION)
		{
			if (self.profile.on_peer_refused) self.profile.on_peer_refused(self.profile.context, self);
			return false;
		}
		if (self.link_count() >= self.config.physical_cap + self.config.probe_budget + 2)
		{
			if (self.profile.on_peer_refused) self.profile.on_peer_refused(self.profile.context, self);
			return false;
		}
		foreach (&slot : self.links)
		{
			if (slot.used) continue;
			*slot = { .used = true, .conn = conn, .since = now, .rtt = -1 };
			l = slot;
			break;
		}
		if (!l) return false;
		// Match an introduction by the endpoint the server advertised.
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
	return true;
}

fn void ClientCore.start_probe(&self, Link* l, long now)
{
	l.probing = true;
	l.probes_sent = 0;
	l.replies = 0;
	l.next_probe = now;
	l.probe_deadline = now + self.config.probe_timeout;
}

// Three short request-response probes 100 ms apart; two valid replies give the median RTT.
fn void ClientCore.finish_probe(&self, Link* l, bool ok, long now)
{
	if (!l.probing) return;
	l.probing = false;
	if (ok)
	{
		long a = l.samples[0];
		long b = l.samples[1];
		long rtt = (a + b) / 2;
		if (l.replies >= 3)
		{
			long c = l.samples[2];
			long low = a < b ? a : b;
			long high = a < b ? b : a;
			rtt = c < low ? low : c > high ? high : c;
		}
		l.rtt = rtt;
	}
	Msg done = msg(MsgType.PROBE_DONE, l.pair, l.session, ok ? (ulong)l.rtt : 0, ok ? 1 : 0);
	(void)self.send(UPSTREAM, &done);
	if (self.config.direct_preview)
	{
		if (ok) { self.metrics.probe_successes++; }
		else { self.metrics.probe_failures++; }
	}
	else if (self.profile.on_probe_result)
	{
		self.profile.on_probe_result(self.profile.context, self, l, ok, now);
	}
}

// An inbound control/preview record on a peer link: hello, probes and replies are shared
// mechanics; everything else is handled by the client core or rejected.
fn void ClientCore.on_peer_record(&self, int conn, Msg* m, long now)
{
	Link* l = self.link_by_conn(conn);
	if (!l)
	{
		self.metrics.peer_invalid++;
		return;
	}
	if (m.type == MsgType.PEER_HELLO)
	{
		IntroRec* i = self.intro(m.f[0]);
		// Bound to a server-issued, pair-specific introduction and the expected sessions.
		if (!i || m.f[1] != i.partner || m.f[2] != self.session || (l.session && l.session != i.partner))
		{
			if (self.config.direct_preview)
			{
				self.metrics.hellos_rejected++;
			}
			else if (self.profile.on_hello_rejected)
			{
				self.profile.on_hello_rejected(self.profile.context, self);
			}
			return;
		}
		l.pair = i.pair;
		l.session = i.partner;
		self.send_hello(l);
		if (!l.ready)
		{
			l.ready = true;
			(void)self.bind_peer(l.session, conn);
			if (self.config.direct_preview)
			{
				if (i.initiator && !l.probing) self.start_probe(l, now);
			}
			else if (self.profile.on_peer_ready)
			{
				self.profile.on_peer_ready(self.profile.context, self, l, now);
			}
			else if (!l.probing)
			{
				self.start_probe(l, now);
			}
		}
		return;
	}
	// Probes only travel on validated links.
	if (!l.ready)
	{
		self.metrics.peer_invalid++;
		return;
	}
	if (self.config.direct_preview) l.last_used = now;
	if (m.type == MsgType.PROBE)
	{
		Msg reply = msg(MsgType.PROBE_REPLY, m.f[0], m.f[1], m.f[2]);
		(void)self.send(conn, &reply);
		return;
	}
	if (m.type == MsgType.PROBE_REPLY)
	{
		for (int k = 0; k < l.probes_sent; k++)
		{
			if (l.nonces[k] != m.f[1] || !l.sent_at[k]) continue;
			if (l.replies < PROBES) l.samples[l.replies++] = now - l.sent_at[k];
			l.sent_at[k] = 0;
		}
		if (l.replies >= 2) self.finish_probe(l, true, now);
	}
}

// A server introduction record: stores the endpoint, matches an existing link or queues a dial,
// and tells the profile about the policy-level bookkeeping it may keep.
fn void ClientCore.on_introduction(&self, Msg* m, long now)
{
	if (self.config.direct_preview)
	{
		self.direct_on_introduction(m, now);
		return;
	}
	ulong partner = m.f[1];
	if (!m.f[0] || !m.f[4])
	{
		// Declined: the partner had no probe slot or is not reachable as a peer.
		if (self.profile.on_introduction_declined) self.profile.on_introduction_declined(self.profile.context, self, partner, now);
		return;
	}
	IntroRec* known = self.intro(m.f[0]);
	if (self.profile.on_introduction) self.profile.on_introduction(self.profile.context, self, m.f[0], partner, known != null, now);
	if (known)
	{
		if (!self.profile.on_introduction)
		{
			Link* linked = self.link_to(partner);
			if (linked && !linked.probing) self.start_probe(linked, now);
		}
		return;
	}
	IntroRec* slot = null;
	foreach (&i : self.intros)
	{
		if (!i.used || i.expires <= now)
		{
			slot = i;
			break;
		}
	}
	if (!slot) return;
	*slot = { .used = true, .pair = m.f[0], .partner = partner, .ipv4 = (uint)m.f[2], .port = (ushort)m.f[3],
		.expires = now + (long)m.f[4] * MS, .initiator = m.f[5] != 0 };
	Link* existing = self.link_to(partner);
	if (existing)
	{
		// The physical link already exists (reverse route or another group): probe on it.
		existing.pair = slot.pair;
		self.start_probe(existing, now);
		return;
	}
	if (slot.initiator && self.dial_count < self.dials.len && self.link_count() < self.config.physical_cap + self.config.probe_budget)
	{
		self.dials[self.dial_count++] = { .pair = slot.pair, .partner = partner, .ipv4 = slot.ipv4, .port = slot.port };
		slot.dialed = true;
	}
}

// Smoothed transport RTT for an active link. Profiles receive the result; the link record always
// keeps it.
fn void ClientCore.on_link_rtt(&self, int conn, long rtt, long now)
{
	Link* l = self.link_by_conn(conn);
	if (!l || !l.ready || rtt < 0) return;
	l.rtt = rtt;
	if (self.profile.on_link_rtt) self.profile.on_link_rtt(self.profile.context, self, l, rtt, now);
}

// Link maintenance: hello deadlines, probe schedules and expired introductions. Kept separate so
// a profile can place it at the right point in its service tick.
fn void ClientCore.service_links(&self, long now)
{
	foreach (&l : self.links)
	{
		if (!l.used) continue;
		if (!l.ready && now - l.since > HELLO_TIMEOUT)
		{
			if (self.config.direct_preview)
			{
				self.metrics.hellos_rejected++;
			}
			else if (self.profile.on_hello_timeout)
			{
				self.profile.on_hello_timeout(self.profile.context, self, l, now);
			}
			self.hangup(l);
			continue;
		}
		if (l.probing)
		{
			if (now >= l.probe_deadline)
			{
				self.finish_probe(l, l.replies >= 2, now);
			}
			else if (l.probes_sent < PROBES && now >= l.next_probe)
			{
				int k = l.probes_sent++;
				l.nonces[k] = ++self.next_nonce;
				l.sent_at[k] = now;
				l.next_probe = now + self.config.probe_spacing;
				Msg probe = msg(MsgType.PROBE, l.pair, l.nonces[k], (ulong)now);
				(void)self.send(l.conn, &probe);
			}
		}
	}
	long intro_grace = self.config.direct_preview ? self.config.stale_measurement : HELLO_TIMEOUT;
	foreach (&i : self.intros) if (i.used && i.expires + intro_grace < now) *i = {};
}
