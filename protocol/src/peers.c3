module lmp;

import std::core::mem;

// Client-side discovery: the bounded candidate table, cooldowns, introductions, physical peer
// links with their hello handshake, RTT probes, admission requests and route bookkeeping.
// Candidate states: discovered -> probing -> standby -> offered -> active; failures cool down.
// Physical connection state is kept apart from each directed grant: one link can carry routes in
// both directions and in several groups, and the incoming and outgoing budgets apply to routes.

enum CandidateState : char
{
	DISCOVERED,
	PROBING,
	STANDBY,
	OFFERED,
	ACTIVE,
}

enum Selection : char
{
	MESH,      // admit every reachable candidate up to the (n - 1) budgets
	RANDOM,    // bounded random peers, same checks, no scoring
	ADAPTIVE,  // scoring, hysteresis and replacement (selection.c3)
}

const int MAX_CANDIDATES = 32;
const int MAX_LINKS = 40;
const int MAX_COOLDOWNS = 32;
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

struct Candidate
{
	bool used;
	ulong session;
	ulong group;
	CandidateState state;
	long state_since;
	long rtt;            // direct RTT, microseconds; -1 unknown
	long measured_at;
	long server_rtt;     // the candidate's RTT to the server (PEER_TIMING); -1 unknown
	ulong request;       // pending admission request
	ulong grant;         // active outgoing grant
	long active_since;
	// Measured usefulness (selection.c3).
	double rate;
	double useful;
	double lead;
	long matched;
	long useful_count;
	long eligible;
	double estimate;     // estimated saving, microseconds
	bool estimate_known;
	long last_report;
	long last_report_useful;
	double group_rate;
	int low_evaluations;
	long last_useful;
}

struct Cooldown
{
	ulong session;
	long until;
	int failures;
	bool declined;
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

struct DiscoveryMetrics
{
	long discover_requests;
	long candidates_received;
	long introductions;
	long declined_introductions;
	long probe_successes;
	long probe_failures;
	long admissions;
	long admission_declines;
	long offers_accepted;
	long offers_declined;
	long hellos_rejected;
	long refused_connections;
	long replacements;
	long demotions;
}

struct Discovery
{
	Config config;
	Selection selection;
	bool enabled;
	Rng rng;
	Candidate[MAX_CANDIDATES] candidates;
	Cooldown[MAX_COOLDOWNS] cooldowns;
	Link[MAX_LINKS] links;
	IntroRec[16] intros;
	Dial[8] dials;
	int dial_count;
	Dial current_dial;
	int[16] hangups;
	int hangup_count;
	long next_discover;
	long next_explore;
	long next_evaluate;
	long next_report;
	ulong next_request;
	ulong next_nonce;
	bool bootstrapped;
	bool refresh_wanted;
	long last_request;
	int incoming_pending;
	DiscoveryMetrics metrics;
}

fn void Discovery.init(&self, Config config)
{
	*self = { .config = config, .selection = Selection.RANDOM };
}

fn void Discovery.free(&self)
{
}

// Peer discovery runs only for clients that advertised MODE_PEERS.
fn void Discovery.enable(&self, Selection selection, ulong seed)
{
	self.enabled = true;
	self.selection = selection;
	self.rng = { seed };
}

fn int Discovery.candidate_count(&self)
{
	int n;
	foreach (&c : self.candidates) if (c.used) n++;
	return n;
}

fn long Discovery.best_rtt_ms(&self)
{
	long best = -1;
	foreach (&c : self.candidates)
	{
		if (c.used && c.state == CandidateState.ACTIVE && c.rtt >= 0 && (best < 0 || c.rtt < best)) best = c.rtt;
	}
	return best < 0 ? -1 : best / 1000;
}

fn long Discovery.mean_lead_ms(&self)
{
	double total;
	int n;
	foreach (&c : self.candidates)
	{
		if (c.used && c.state == CandidateState.ACTIVE && c.matched)
		{
			total += c.lead;
			n++;
		}
	}
	return n ? (long)(total / n / 1000) : -1;
}

fn Candidate* Discovery.candidate(&self, ulong session)
{
	foreach (&c : self.candidates) if (c.used && c.session == session) return c;
	return null;
}

fn Link* Discovery.link_by_conn(&self, int conn)
{
	foreach (&l : self.links) if (l.used && l.conn == conn) return l;
	return null;
}

fn Link* Discovery.link_to(&self, ulong session)
{
	foreach (&l : self.links) if (l.used && l.ready && l.session == session) return l;
	return null;
}

fn int Discovery.link_count(&self)
{
	int n;
	foreach (&l : self.links) if (l.used) n++;
	return n;
}

fn IntroRec* Discovery.intro(&self, ulong pair)
{
	foreach (&i : self.intros) if (i.used && i.pair == pair) return i;
	return null;
}

fn bool Discovery.cooling(&self, ulong session, long now)
{
	foreach (&c : self.cooldowns) if (c.session == session && c.until > now) return true;
	return false;
}

// Failed candidates cool down for 30 s, doubling to 5 minutes; declines are recorded apart from
// network failures. At most `cooldown_records` records are kept besides the candidate table.
fn void Discovery.cool(&self, ulong session, long now, bool declined)
{
	Cooldown* record = null;
	foreach (&c : self.cooldowns) if (c.session == session) record = c;
	// One incident cools once: a demotion followed by the loss of the same link does not double.
	if (record && record.until > now) return;
	if (!record)
	{
		long oldest = long::max;
		int limit = self.config.cooldown_records < MAX_COOLDOWNS ? self.config.cooldown_records : MAX_COOLDOWNS;
		for (int i = 0; i < limit; i++)
		{
			Cooldown* c = &self.cooldowns[i];
			if (!c.session)
			{
				record = c;
				break;
			}
			if (c.until < oldest)
			{
				oldest = c.until;
				record = c;
			}
		}
		*record = { .session = session };
	}
	long period = self.config.cooldown_initial;
	for (int i = 0; i < record.failures && period < self.config.cooldown_max; i++) period *= 2;
	if (period > self.config.cooldown_max) period = self.config.cooldown_max;
	record.failures++;
	record.declined = declined;
	record.until = now + period;
}

fn void Discovery.drop_candidate(&self, Candidate* c)
{
	*c = {};
}

fn void Discovery.on_membership(&self, ClientCore* core)
{
	// Coalesce candidate refreshes on membership change to at most one request per period.
	if (!self.enabled) return;
	if (!self.bootstrapped)
	{
		self.next_discover = 1;
		return;
	}
	// Spatial crossings change memberships about once a second: refresh at most once per period.
	self.refresh_wanted = true;
}

// The publication moved (a spatial crossing): candidates found for the old group are tried in
// the new one; the server rechecks relevance at introduction and admission.
fn void Discovery.on_publication_moved(&self, ulong from, ulong to)
{
	foreach (&c : self.candidates) if (c.used && c.group == from && c.state != CandidateState.ACTIVE) c.group = to;
}

fn bool Discovery.publishing(&self, ClientCore* core)
{
	foreach (&s : core.subscriptions) if (s.active && s.role == ROLE_PUBLISH) return true;
	return false;
}

fn void Discovery.request_candidates(&self, ClientCore* core, int count, long now)
{
	if (count <= 0) return;
	Msg m = msg(MsgType.DISCOVER, ++self.next_request, (ulong)(count > 255 ? 255 : count));
	foreach (&c : self.candidates)
	{
		if (c.used && m.list_len < MAX_LIST) m.list[m.list_len++] = c.session;
	}
	foreach (&c : self.cooldowns)
	{
		if (c.session && c.until > now && m.list_len < MAX_LIST) m.list[m.list_len++] = c.session;
	}
	core.send(UPSTREAM, &m);
	self.metrics.discover_requests++;
	self.last_request = now;
}

fn void Discovery.on_upstream(&self, ClientCore* core, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.CANDIDATES:
			for (int i = 0; i + 1 < m.list_len; i += 2) self.add_candidate(core, m.list[i], m.list[i + 1], now);
		case MsgType.PEER_TIMING:
			Candidate* c = self.candidate(m.f[0]);
			if (c) c.server_rtt = m.f[1] ? (long)m.f[1] : -1;
		case MsgType.INTRODUCTION:
			self.on_introduction(core, m, now);
		case MsgType.ADMIT_OFFER:
			self.on_offer(core, m, now);
		case MsgType.ADMIT_REPLY:
			foreach (&c : self.candidates)
			{
				if (!c.used || c.request != m.f[0]) continue;
				c.request = 0;
				if (!m.f[1])
				{
					// Declines are recorded apart from network failures; the candidate cools down.
					self.metrics.admission_declines++;
					self.cool(c.session, now, true);
					self.drop_candidate(c);
				}
			}
		default:
			core.metrics.upstream_invalid++;
	}
}

fn void Discovery.add_candidate(&self, ClientCore* core, ulong session, ulong group, long now)
{
	if (!session || session == core.session || self.cooling(session, now)) return;
	self.metrics.candidates_received++;
	Candidate* existing = self.candidate(session);
	if (existing) return;
	// Fill vacancies; replace cached standby records only when the table is full of them.
	Candidate* slot = null;
	int used;
	foreach (&c : self.candidates)
	{
		if (c.used)
		{
			used++;
		}
		else if (!slot)
		{
			slot = c;
		}
	}
	if (used >= self.config.candidate_cap || !slot)
	{
		Candidate* oldest = null;
		foreach (&c : self.candidates)
		{
			if (!c.used || c.state != CandidateState.STANDBY) continue;
			if (!oldest || c.state_since < oldest.state_since) oldest = c;
		}
		if (!oldest || now - oldest.state_since < self.config.stale_measurement) return;
		slot = oldest;
	}
	*slot = { .used = true, .session = session, .group = group, .state = CandidateState.DISCOVERED, .state_since = now,
		.rtt = -1, .server_rtt = -1 };
}

fn void Discovery.on_introduction(&self, ClientCore* core, Msg* m, long now)
{
	ulong partner = m.f[1];
	if (!m.f[0] || !m.f[4])
	{
		// Declined: the partner had no probe slot or is not reachable as a peer.
		self.metrics.declined_introductions++;
		Candidate* c = self.candidate(partner);
		if (c && c.state == CandidateState.PROBING)
		{
			self.cool(partner, now, true);
			self.drop_candidate(c);
		}
		return;
	}
	self.metrics.introductions++;
	IntroRec* known = self.intro(m.f[0]);
	if (known)
	{
		Link* linked = self.link_to(partner);
		if (linked && !linked.probing)
		{
			Candidate* c = self.candidate(partner);
			if (c && c.state == CandidateState.PROBING) self.start_probe(linked, now);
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
	// A peer can be the target of someone else's probe: track it as a candidate only when we publish to it.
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

fn Dial* Discovery.next_dial(&self)
{
	if (!self.dial_count) return null;
	self.current_dial = self.dials[0];
	for (int i = 1; i < self.dial_count; i++) self.dials[i - 1] = self.dials[i];
	self.dial_count--;
	return &self.current_dial;
}

fn void Discovery.dialed(&self, ClientCore* core, Dial* dial, int conn, long now)
{
	if (conn < 0)
	{
		Candidate* c = self.candidate(dial.partner);
		if (c) c.state = CandidateState.DISCOVERED;
		return;
	}
	foreach (&l : self.links)
	{
		if (l.used) continue;
		*l = { .used = true, .conn = conn, .pair = dial.pair, .session = dial.partner, .outbound = true, .since = now, .rtt = -1 };
		return;
	}
}

fn int Discovery.next_hangup(&self)
{
	if (!self.hangup_count) return 0;
	int conn = self.hangups[0];
	for (int i = 1; i < self.hangup_count; i++) self.hangups[i - 1] = self.hangups[i];
	self.hangup_count--;
	return conn;
}

fn void Discovery.hangup(&self, ClientCore* core, Link* l)
{
	if (self.hangup_count < self.hangups.len) self.hangups[self.hangup_count++] = l.conn;
	*l = {};
}

// A physical peer connection completed. Peer links use their own connect data, so a stray
// server-protocol connection is refused; nothing flows before a valid Peer hello.
fn bool Discovery.on_peer_connected(&self, ClientCore* core, int conn, uint data, uint ipv4, ushort port, long now)
{
	if (!self.enabled)
	{
		self.metrics.refused_connections++;
		return false;
	}
	Link* l = self.link_by_conn(conn);
	if (!l)
	{
		// Inbound: only peer connect data is accepted. (ENet reports no data for our own dials.)
		if (data != PEER_VERSION)
		{
			self.metrics.refused_connections++;
			return false;
		}
		if (self.link_count() >= self.config.physical_cap + self.config.probe_budget + 2)
		{
			self.metrics.refused_connections++;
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
	self.send_hello(core, l);
	return true;
}

fn void Discovery.send_hello(&self, ClientCore* core, Link* l)
{
	if (l.hello_sent || !l.pair) return;
	IntroRec* i = self.intro(l.pair);
	if (!i) return;
	Msg hello = msg(MsgType.PEER_HELLO, l.pair, core.session, i.partner, 0);
	if (core.send(l.conn, &hello)) l.hello_sent = true;
}

fn void Discovery.on_peer(&self, ClientCore* core, int conn, Msg* m, long now)
{
	Link* l = self.link_by_conn(conn);
	if (!l)
	{
		core.metrics.peer_invalid++;
		return;
	}
	if (m.type == MsgType.PEER_HELLO)
	{
		IntroRec* i = self.intro(m.f[0]);
		// Bound to a server-issued, pair-specific introduction and the expected sessions.
		if (!i || m.f[1] != i.partner || m.f[2] != core.session || (l.session && l.session != i.partner))
		{
			self.metrics.hellos_rejected++;
			return;
		}
		l.pair = i.pair;
		l.session = i.partner;
		self.send_hello(core, l);
		if (!l.ready)
		{
			l.ready = true;
			(void)core.bind_peer(l.session, conn);
			Candidate* c = self.candidate(l.session);
			if (c && c.state == CandidateState.PROBING) self.start_probe(l, now);
		}
		return;
	}
	// Probes only travel on validated links.
	if (!l.ready)
	{
		core.metrics.peer_invalid++;
		return;
	}
	if (m.type == MsgType.PROBE)
	{
		Msg reply = msg(MsgType.PROBE_REPLY, m.f[0], m.f[1], m.f[2]);
		(void)core.send(conn, &reply);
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
		if (l.replies >= 2) self.finish_probe(core, l, true, now);
	}
}

fn void Discovery.start_probe(&self, Link* l, long now)
{
	l.probing = true;
	l.probes_sent = 0;
	l.replies = 0;
	l.next_probe = now;
	l.probe_deadline = now + self.config.probe_timeout;
}

// Three short request-response probes 100 ms apart; two valid replies give the median RTT.
fn void Discovery.finish_probe(&self, ClientCore* core, Link* l, bool ok, long now)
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
	core.send(UPSTREAM, &done);
	Candidate* c = self.candidate(l.session);
	if (!c) return;
	if (ok)
	{
		self.metrics.probe_successes++;
		c.rtt = l.rtt;
		c.measured_at = now;
		if (c.state == CandidateState.PROBING)
		{
			c.state = CandidateState.STANDBY;
			c.state_since = now;
			// A fresh measurement is evaluated at once rather than at the next period.
			self.next_evaluate = now;
		}
	}
	else
	{
		self.metrics.probe_failures++;
		self.cool(c.session, now, false);
		self.drop_candidate(c);
	}
}

fn bool Discovery.link_needed(&self, ClientCore* core, Link* l, long now)
{
	if (l.probing || !l.ready) return true;
	foreach (&g : core.grants)
	{
		if (g.used && (g.publisher == l.session || g.subscriber == l.session)) return true;
	}
	Candidate* c = self.candidate(l.session);
	// Without a candidate here this side is only a potential recipient: the publisher's side
	// decides, so the link is kept until it has been idle for the demotion period.
	if (!c) return now - (l.last_used > l.since ? l.last_used : l.since) < self.config.idle_demote;
	if (c.state == CandidateState.OFFERED || c.state == CandidateState.ACTIVE) return true;
	// Adaptive selection keeps the link of a freshly measured, promising standby candidate until
	// the next evaluation decides; other standby entries keep metadata only.
	return self.selection == Selection.ADAPTIVE && c.state == CandidateState.STANDBY && c.measured_at &&
		now - c.measured_at < self.config.stale_measurement && !self.cooling(c.session, now) &&
		(!c.estimate_known || c.estimate >= (double)self.config.enter_saving);
}

// A session left the server: forget it as a candidate and close any link to it.
fn void Discovery.forget(&self, ClientCore* core, ulong session)
{
	Candidate* c = self.candidate(session);
	if (c) self.drop_candidate(c);
	foreach (&l : self.links) if (l.used && l.session == session) self.hangup(core, l);
}

fn void Discovery.on_peer_lost(&self, ClientCore* core, ulong session, bool graceful = false)
{
	bool had_link;
	foreach (&l : self.links)
	{
		if (!l.used || l.session != session) continue;
		had_link = true;
		*l = {};
	}
	Candidate* c = self.candidate(session);
	// A link either side closed on purpose (an unneeded standby or probe link) is not a failure.
	if (c && had_link && graceful && c.state != CandidateState.PROBING)
	{
		if (c.state == CandidateState.ACTIVE)
		{
			c.state = CandidateState.STANDBY;
			c.state_since = c.measured_at;
			c.grant = 0;
		}
	}
	else if (c && had_link)
	{
		if (c.state == CandidateState.ACTIVE) self.metrics.demotions++;
		self.cool(session, c.state_since, false);
		self.drop_candidate(c);
	}
	// Grants over the lost link are released so both budgets free up.
	foreach (&g : core.grants)
	{
		if (!g.used || (g.publisher != session && g.subscriber != session)) continue;
		Msg release = msg(MsgType.RELEASE, g.id, 7);
		core.send(UPSTREAM, &release);
	}
}

// The recipient side of admission: accept while incoming budget remains.
fn void Discovery.on_offer(&self, ClientCore* core, Msg* m, long now)
{
	bool accept = self.enabled && core.direction_count(false) < self.config.incoming_cap;
	if (accept && self.selection == Selection.ADAPTIVE) accept = self.accept_incoming(core, m.f[1], (long)m.f[3], now);
	Msg reply = msg(MsgType.ADMIT_REPLY, m.f[0], accept ? 1 : 0);
	core.send(UPSTREAM, &reply);
	if (accept)
	{
		self.metrics.offers_accepted++;
	}
	else
	{
		self.metrics.offers_declined++;
	}
}

fn void Discovery.on_grant(&self, ClientCore* core, ClientGrant* g, long now)
{
	if (g.publisher != core.session) return;
	Candidate* c = self.candidate(g.subscriber);
	if (!c)
	{
		// A grant for a recipient we no longer track (e.g. after a table refresh): keep it visible.
		foreach (&slot : self.candidates)
		{
			if (slot.used) continue;
			*slot = { .used = true, .session = g.subscriber, .group = g.group, .rtt = -1, .server_rtt = -1 };
			c = slot;
			break;
		}
		if (!c) return;
	}
	c.state = CandidateState.ACTIVE;
	c.state_since = now;
	c.active_since = now;
	c.grant = g.id;
	c.request = 0;
	c.last_report = 0;
	c.low_evaluations = 0;
	c.last_useful = now;
}

fn void Discovery.on_grant_gone(&self, ClientCore* core, ulong subscriber, long now)
{
	Candidate* c = self.candidate(subscriber);
	if (c && c.state == CandidateState.ACTIVE)
	{
		c.state = CandidateState.STANDBY;
		c.state_since = now;
		c.grant = 0;
	}
}

fn void Discovery.on_preview_arrival(&self, ClientCore* core, int conn, OpId id, long now)
{
	Link* l = self.link_by_conn(conn);
	if (l) l.last_used = now;
}

fn int Discovery.outgoing_in_use(&self)
{
	int n;
	foreach (&c : self.candidates)
	{
		if (c.used && (c.state == CandidateState.ACTIVE || c.state == CandidateState.OFFERED)) n++;
	}
	return n;
}

fn void Discovery.ask_admission(&self, ClientCore* core, Candidate* c, long now, ulong replaces = 0)
{
	c.request = ++self.next_request;
	c.state = CandidateState.OFFERED;
	c.state_since = now;
	Msg ask = msg(MsgType.ADMIT_ASK, c.request, c.session, c.group, (ulong)(c.estimate > 0 ? c.estimate : 0), 0);
	if (replaces)
	{
		ask.flags = 1;
		ask.f[4] = replaces;
		self.metrics.replacements++;
	}
	core.send(UPSTREAM, &ask);
	self.metrics.admissions++;
}

fn void Discovery.service(&self, ClientCore* core, long now)
{
	if (!self.enabled || !core.welcomed) return;
	bool publishing = self.publishing(core);
	// Bootstrap after membership approval, then explore with jittered timers.
	if (publishing && self.next_discover && now >= self.next_discover)
	{
		int vacant = self.config.candidate_cap - self.candidate_count();
		int draws = self.bootstrapped ? vacant : (vacant < self.config.bootstrap_draws ? vacant : self.config.bootstrap_draws);
		self.request_candidates(core, draws, now);
		self.bootstrapped = true;
		self.next_discover = 0;
		if (!self.next_explore) self.next_explore = now + self.config.explore_interval / 2 + self.rng.below(self.config.explore_interval);
	}
	// Fill vacancies: while fewer candidates than the outgoing budget are known, refresh at the
	// coalesced membership-refresh rate instead of waiting for the next exploration round.
	if (publishing && self.bootstrapped && !self.next_discover &&
		(self.candidate_count() < self.config.outgoing_cap || self.refresh_wanted) &&
		now - self.last_request >= self.config.refresh_coalesce)
	{
		self.next_discover = now;
		self.refresh_wanted = false;
	}
	if (publishing && self.next_explore && now >= self.next_explore)
	{
		// Explore without evicting an active route: only into free or stale-standby space.
		int count = self.config.explore_count;
		int vacant = self.config.candidate_cap - self.candidate_count();
		self.request_candidates(core, vacant > count ? vacant : count, now);
		self.next_explore = now + self.config.explore_interval / 2 + self.rng.below(self.config.explore_interval);
	}
	// Probe discovered candidates within the probe budget.
	int probing;
	foreach (&c : self.candidates) if (c.used && c.state == CandidateState.PROBING) probing++;
	foreach (&c : self.candidates)
	{
		if (!c.used) continue;
		if (c.state == CandidateState.PROBING && now - c.state_since > self.config.probe_timeout + SEC)
		{
			self.metrics.probe_failures++;
			self.cool(c.session, now, false);
			self.drop_candidate(c);
			probing--;
			continue;
		}
		bool stale = c.state == CandidateState.STANDBY && now - c.measured_at > self.config.stale_measurement;
		if ((c.state != CandidateState.DISCOVERED && !stale) || probing >= self.config.probe_budget) continue;
		if (self.cooling(c.session, now)) continue;
		c.state = CandidateState.PROBING;
		c.state_since = now;
		probing++;
		Link* existing = self.link_to(c.session);
		if (existing)
		{
			existing.pair = existing.pair ? existing.pair : 1;
			self.start_probe(existing, now);
		}
		else
		{
			Msg ask = msg(MsgType.PROBE_ASK, c.session, c.group);
			core.send(UPSTREAM, &ask);
		}
	}
	// Probe schedules and handshake deadlines on physical links.
	foreach (&l : self.links)
	{
		if (!l.used) continue;
		if (!l.ready && now - l.since > HELLO_TIMEOUT)
		{
			self.metrics.hellos_rejected++;
			Candidate* c = self.candidate(l.session);
			if (c && c.state == CandidateState.PROBING)
			{
				self.cool(c.session, now, false);
				self.drop_candidate(c);
			}
			self.hangup(core, l);
			continue;
		}
		if (l.probing)
		{
			if (now >= l.probe_deadline)
			{
				self.finish_probe(core, l, l.replies >= 2, now);
			}
			else if (l.probes_sent < PROBES && now >= l.next_probe)
			{
				int k = l.probes_sent++;
				l.nonces[k] = ++self.next_nonce;
				l.sent_at[k] = now;
				l.next_probe = now + self.config.probe_spacing;
				Msg probe = msg(MsgType.PROBE, l.pair, l.nonces[k], (ulong)now);
				(void)core.send(l.conn, &probe);
			}
		}
	}
	foreach (&i : self.intros) if (i.used && i.expires + HELLO_TIMEOUT < now) *i = {};
	self.select(core, now);
	// Standby entries keep metadata without open sockets; unselected ones are removed after 60 s.
	foreach (&l : self.links)
	{
		if (l.used && l.ready && !self.link_needed(core, l, now) && now - l.since > self.config.probe_timeout) self.hangup(core, l);
	}
	foreach (&c : self.candidates)
	{
		if (c.used && c.state == CandidateState.STANDBY && now - c.state_since > self.config.standby_expiry) self.drop_candidate(c);
	}
}

// Mesh and random selection: admit reachable, measured candidates while the outgoing budget
// lasts. Adaptive selection scores them first (selection.c3).
fn void Discovery.select(&self, ClientCore* core, long now)
{
	if (self.selection == Selection.ADAPTIVE)
	{
		self.select_adaptive(core, now);
		return;
	}
	foreach (&c : self.candidates)
	{
		if (self.outgoing_in_use() >= self.config.outgoing_cap) return;
		if (!c.used || c.state != CandidateState.STANDBY || c.request || self.cooling(c.session, now)) continue;
		if (now - c.measured_at > self.config.stale_measurement || !self.link_to(c.session)) continue;
		self.ask_admission(core, c, now);
	}
}
