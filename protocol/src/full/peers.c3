module lmp_full;

import lmp;
import std::core::mem;

// Full-profile client policy: the bounded candidate table, cooldowns, candidate discovery
// timers, admission requests, adaptive selection and route REPORTs. Physical peer links, their
// PEER_HELLO handshake, RTT probes and dial/hangup queues are shared mechanics owned by lmp.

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
const int MAX_COOLDOWNS = 32;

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

// Receiver-side usefulness per publisher for decided streams (COVERED streams keep their own).
struct RouteTally
{
	ulong publisher;
	ulong grant;              // the incoming grant the reported totals belong to
	long eligible;
	long useful;
	long lead_sum;
	// Totals already reported, per publisher.
	long reported_eligible;
	long reported_useful;
	long reported_lead;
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
	long next_discover;
	long next_explore;
	long next_evaluate;
	long next_report;
	long next_route_report;
	ulong next_request;
	bool bootstrapped;
	bool refresh_wanted;
	long last_request;
	int incoming_pending;
	RouteTally[lmp::MAX_PUBLISHERS] tallies;
	DiscoveryMetrics metrics;
}

fn void Discovery.attach(&self, ClientCore* core, Selection selection, ulong seed)
{
	*self = { .config = core.config, .selection = selection, .enabled = true, .rng = { seed } };
	core.profile = {
		.context = self,
		.on_message = &client_on_message,
		.on_pre_service = &client_on_pre_service,
		.on_service = &client_on_service,
		.on_event = &client_on_event,
		.on_grant = &client_on_grant,
		.on_grant_gone = &client_on_grant_gone,
		.on_session_forgotten = &client_on_session_forgotten,
		.on_peer_lost = &client_on_peer_lost,
		.on_report = &client_on_report,
		.on_peer_ready = &client_on_peer_ready,
		.on_probe_result = &client_on_probe_result,
		.on_hello_timeout = &client_on_hello_timeout,
		.on_hello_rejected = &client_on_hello_rejected,
		.on_peer_refused = &client_on_peer_refused,
		.on_link_rtt = &client_on_link_rtt,
		.on_introduction = &client_on_introduction,
		.on_introduction_declined = &client_on_introduction_declined,
		.on_peer_timing = &client_on_peer_timing,
		.on_membership = &client_on_membership,
		.on_publication_moved = &client_on_publication_moved,
		.on_dial_failed = &client_on_dial_failed,
	};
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
	foreach (&s : core.subscriptions) if (s.active && s.role == lmp::ROLE_PUBLISH) return true;
	return false;
}

fn void Discovery.request_candidates(&self, ClientCore* core, int count, long now)
{
	if (count <= 0) return;
	Msg m = lmp::msg(MsgType.DISCOVER, ++self.next_request, (ulong)(count > 255 ? 255 : count));
	foreach (&c : self.candidates)
	{
		if (c.used && m.list_len < lmp::MAX_LIST) m.list[m.list_len++] = c.session;
	}
	foreach (&c : self.cooldowns)
	{
		if (c.session && c.until > now && m.list_len < lmp::MAX_LIST) m.list[m.list_len++] = c.session;
	}
	core.send(lmp::UPSTREAM, &m);
	self.metrics.discover_requests++;
	self.last_request = now;
}

fn void Discovery.on_message(&self, ClientCore* core, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.CANDIDATES:
			for (int i = 0; i + 1 < m.list_len; i += 2) self.add_candidate(core, m.list[i], m.list[i + 1], now);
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

fn void Discovery.on_introduction_declined(&self, ClientCore* core, ulong partner, long now)
{
	// Declined: the partner had no probe slot or is not reachable as a peer.
	self.metrics.declined_introductions++;
	Candidate* c = self.candidate(partner);
	if (c && c.state == CandidateState.PROBING)
	{
		self.cool(partner, now, true);
		self.drop_candidate(c);
	}
}

fn void Discovery.on_introduction(&self, ClientCore* core, ulong pair, ulong partner, bool known, long now)
{
	self.metrics.introductions++;
	if (!known) return;
	Link* linked = core.link_to(partner);
	if (linked && !linked.probing)
	{
		Candidate* c = self.candidate(partner);
		if (c && c.state == CandidateState.PROBING) core.start_probe(linked, now);
	}
}

fn void Discovery.on_peer_ready(&self, ClientCore* core, Link* l, long now)
{
	Candidate* c = self.candidate(l.session);
	if (c && c.state == CandidateState.PROBING) core.start_probe(l, now);
}

fn void Discovery.on_probe_result(&self, ClientCore* core, Link* l, bool ok, long now)
{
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

fn void Discovery.on_hello_timeout(&self, ClientCore* core, Link* l, long now)
{
	self.metrics.hellos_rejected++;
	Candidate* c = self.candidate(l.session);
	if (c && c.state == CandidateState.PROBING)
	{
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

// A session left the server: forget it as a candidate. The core closes its links.
fn void Discovery.on_session_forgotten(&self, ClientCore* core, ulong session)
{
	Candidate* c = self.candidate(session);
	if (c) self.drop_candidate(c);
}

fn void Discovery.on_peer_lost(&self, ClientCore* core, ulong session, bool graceful, bool had_link)
{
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
}

// The recipient side of admission: accept while incoming budget remains.
fn void Discovery.on_offer(&self, ClientCore* core, Msg* m, long now)
{
	bool accept = self.enabled && core.direction_count(false) < self.config.incoming_cap;
	if (accept && self.selection == Selection.ADAPTIVE) accept = self.accept_incoming(core, m.f[1], (long)m.f[3], now);
	Msg reply = lmp::msg(MsgType.ADMIT_REPLY, m.f[0], accept ? 1 : 0);
	core.send(lmp::UPSTREAM, &reply);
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

fn void Discovery.on_dial_failed(&self, ClientCore* core, ulong partner, long now)
{
	Candidate* c = self.candidate(partner);
	if (c) c.state = CandidateState.DISCOVERED;
}

fn void Discovery.on_peer_timing(&self, ClientCore* core, ulong session, ulong rtt, long now)
{
	Candidate* c = self.candidate(session);
	if (c) c.server_rtt = rtt ? (long)rtt : -1;
}

fn void Discovery.on_link_rtt(&self, ClientCore* core, Link* l, long rtt, long now)
{
	Candidate* c = self.candidate(l.session);
	if (!c || c.state == CandidateState.PROBING) return;
	c.rtt = rtt;
	c.measured_at = now;
}

fn RouteTally* Discovery.tally(&self, ulong publisher)
{
	RouteTally* free_slot = null;
	foreach (&t : self.tallies)
	{
		if (t.publisher == publisher) return t;
		if (!t.publisher && !free_slot) free_slot = t;
	}
	if (free_slot) *free_slot = { .publisher = publisher };
	return free_slot;
}

fn void Discovery.on_event(&self, ClientCore* core, Event* e)
{
	if ((e.type == EventType.DELIVER || e.type == EventType.REJECT) && e.id.session != core.session)
	{
		RouteTally* t = self.tally(e.id.session);
		if (t)
		{
			t.eligible++;
			if (e.matched && e.lead > 0)
			{
				t.useful++;
				t.lead_sum += e.lead;
			}
		}
	}
}

// Every reevaluation period each receiver reports, per incoming route, the operations settled
// since its last report, how many were previewed early and their mean lead. Feedback is used
// for route selection only, never for authority.
fn void Discovery.report_routes(&self, ClientCore* core, long now)
{
	if (now < self.next_route_report) return;
	self.next_route_report = now + self.config.reevaluate_interval;
	foreach (&g : core.grants)
	{
		if (!g.used || g.subscriber != core.session) continue;
		int conn = core.peer_conn(g.publisher);
		if (conn < 0) continue;
		long eligible;
		long useful;
		long lead;
		foreach (&s : core.streams)
		{
			if (!s.used || !s.covered || !s.permits(g.group)) continue;
			CoveredPublisher* p = s.covered.publisher(g.publisher, false);
			if (!p) continue;
			eligible += p.eligible;
			useful += p.useful;
			lead += p.lead_sum;
		}
		RouteTally* t = self.tally(g.publisher);
		if (!t) continue;
		eligible += t.eligible;
		useful += t.useful;
		lead += t.lead_sum;
		if (t.grant != g.id)
		{
			// A new route: measure from its activation, not from the session's start.
			t.grant = g.id;
			t.reported_eligible = eligible;
			t.reported_useful = useful;
			t.reported_lead = lead;
			continue;
		}
		long d_eligible = eligible - t.reported_eligible;
		long d_useful = useful - t.reported_useful;
		long d_lead = lead - t.reported_lead;
		t.reported_eligible = eligible;
		t.reported_useful = useful;
		t.reported_lead = lead;
		if (d_eligible <= 0) continue;
		Msg report = lmp::msg(MsgType.REPORT, g.id, (ulong)d_eligible, d_useful > 0 ? (ulong)(d_lead / d_useful) : 0, (ulong)d_useful);
		(void)core.send(conn, &report);
	}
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
	Msg ask = lmp::msg(MsgType.ADMIT_ASK, c.request, c.session, c.group, (ulong)(c.estimate > 0 ? c.estimate : 0), 0);
	if (replaces)
	{
		ask.flags = 1;
		ask.f[4] = replaces;
		self.metrics.replacements++;
	}
	core.send(lmp::UPSTREAM, &ask);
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
		if (c.state == CandidateState.PROBING && now - c.state_since > self.config.probe_timeout + lmp::SEC)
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
		Link* existing = core.link_to(c.session);
		if (existing)
		{
			existing.pair = existing.pair ? existing.pair : 1;
			core.start_probe(existing, now);
		}
		else
		{
			Msg ask = lmp::msg(MsgType.PROBE_ASK, c.session, c.group);
			core.send(lmp::UPSTREAM, &ask);
		}
	}
	// Probe schedules, handshake deadlines and expired introductions on physical links.
	core.service_links(now);
	self.select(core, now);
	// Standby entries keep metadata without open sockets; unselected ones are removed after 60 s.
	foreach (&l : core.links)
	{
		if (l.used && l.ready && !self.link_needed(core, l, now) && now - l.since > self.config.probe_timeout) core.hangup(l);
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
		if (now - c.measured_at > self.config.stale_measurement || !core.link_to(c.session)) continue;
		self.ask_admission(core, c, now);
	}
}

// ---------------------------------------------------------------------------------------------
// Core profile hooks: thin adapters from the core's profile boundary to this policy.

fn void client_on_message(void* context, ClientCore* core, Msg* m, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_message(core, m, now);
}

fn void client_on_pre_service(void* context, ClientCore* core, long now)
{
	Discovery* self = (Discovery*)context;
	if (core.welcomed) self.report_routes(core, now);
}

fn void client_on_service(void* context, ClientCore* core, long now)
{
	Discovery* self = (Discovery*)context;
	self.service(core, now);
}

fn void client_on_event(void* context, ClientCore* core, Event* e)
{
	Discovery* self = (Discovery*)context;
	self.on_event(core, e);
}

fn void client_on_grant(void* context, ClientCore* core, ClientGrant* g, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_grant(core, g, now);
}

fn void client_on_grant_gone(void* context, ClientCore* core, ulong subscriber, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_grant_gone(core, subscriber, now);
}

fn void client_on_session_forgotten(void* context, ClientCore* core, ulong session)
{
	Discovery* self = (Discovery*)context;
	self.on_session_forgotten(core, session);
}

fn void client_on_peer_lost(void* context, ClientCore* core, ulong session, bool graceful, bool had_link)
{
	Discovery* self = (Discovery*)context;
	self.on_peer_lost(core, session, graceful, had_link);
}

fn void client_on_report(void* context, ClientCore* core, ClientGrant* g, long eligible, long mean_lead, long useful, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_report(core, g, eligible, mean_lead, useful, now);
}

fn void client_on_peer_ready(void* context, ClientCore* core, Link* l, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_peer_ready(core, l, now);
}

fn void client_on_probe_result(void* context, ClientCore* core, Link* l, bool ok, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_probe_result(core, l, ok, now);
}

fn void client_on_hello_timeout(void* context, ClientCore* core, Link* l, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_hello_timeout(core, l, now);
}

fn void client_on_hello_rejected(void* context, ClientCore* core)
{
	Discovery* self = (Discovery*)context;
	self.metrics.hellos_rejected++;
}

fn void client_on_peer_refused(void* context, ClientCore* core)
{
	Discovery* self = (Discovery*)context;
	self.metrics.refused_connections++;
}

fn void client_on_link_rtt(void* context, ClientCore* core, Link* l, long rtt, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_link_rtt(core, l, rtt, now);
}

fn void client_on_introduction(void* context, ClientCore* core, ulong pair, ulong partner, bool known, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_introduction(core, pair, partner, known, now);
}

fn void client_on_introduction_declined(void* context, ClientCore* core, ulong partner, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_introduction_declined(core, partner, now);
}

fn void client_on_peer_timing(void* context, ClientCore* core, ulong session, ulong rtt, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_peer_timing(core, session, rtt, now);
}

fn void client_on_membership(void* context, ClientCore* core)
{
	Discovery* self = (Discovery*)context;
	self.on_membership(core);
}

fn void client_on_publication_moved(void* context, ClientCore* core, ulong from, ulong to)
{
	Discovery* self = (Discovery*)context;
	self.on_publication_moved(from, to);
}

fn void client_on_dial_failed(void* context, ClientCore* core, ulong partner, long now)
{
	Discovery* self = (Discovery*)context;
	self.on_dial_failed(core, partner, now);
}
