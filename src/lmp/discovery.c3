module lmp;

import std::core::mem;

// Bounded candidate discovery, introductions, peer hello, probing and admission.
//
// For each publisher, R is the logical set of interested recipients, D the bounded candidate
// table and N the active outgoing neighbourhood (N within D within R). R is never built: the
// server draws at most 4q random members of the publisher's groups' subscriber arrays, filters
// them and returns what it found, possibly fewer than asked. Endpoints are disclosed only after
// both sides agree to a probe, and data flows only after a server-issued directed grant.

// ---------------------------------------------------------------------------------------------
// Sampling, shared by the server and the scale harness.

alias FeasibleFn = fn bool(void* context, int candidate);

struct SampleStats
{
	long draws;
	long empty_groups;
	long rejected;
}

// Draws up to `requested` distinct candidates for `publisher`: at most 4 * q draws, each picks a
// uniform publication group and a uniform member of its subscriber array. Exclusions, duplicates,
// self and infeasible candidates are skipped; the result may be underfilled.
fn int sample(Index* index, Rng* rng, int publisher, int requested, int candidate_limit, int[] exclude,
	FeasibleFn feasible, void* context, int[] out_sessions, ulong[] out_groups, SampleStats* stats = null)
{
	int q = requested < candidate_limit ? requested : candidate_limit;
	if (q > out_sessions.len) q = (int)out_sessions.len;
	if (q <= 0 || (sz)publisher >= index.sessions.len()) return 0;
	MembershipList* mine = index.sessions.get_ref(publisher);
	int publications;
	foreach (m : *mine) if (m.role == ROLE_PUBLISH) publications++;
	if (!publications) return 0;
	int found;
	for (int draw = 0; draw < 4 * q && found < q; draw++)
	{
		if (stats) stats.draws++;
		// Uniform publication group.
		int pick = (int)rng.below(publications);
		Membership chosen;
		foreach (m : *mine)
		{
			if (m.role != ROLE_PUBLISH) continue;
			if (pick-- == 0)
			{
				chosen = m;
				break;
			}
		}
		GroupSlot* group = index.groups.get_ref(chosen.group);
		sz members = group.subscribers.len();
		if (!members)
		{
			if (stats) stats.empty_groups++;
			continue;
		}
		int j = group.subscribers.get((sz)rng.below(members));
		bool skip = j == publisher;
		foreach (e : exclude) if (e == j) skip = true;
		for (int k = 0; k < found; k++) if (out_sessions[k] == j) skip = true;
		if (!skip && feasible && !feasible(context, j)) skip = true;
		if (skip)
		{
			if (stats) stats.rejected++;
			continue;
		}
		out_sessions[found] = j;
		out_groups[found] = group.id;
		found++;
	}
	return found;
}

// ---------------------------------------------------------------------------------------------
// Server side.

const int MAX_INTRODUCTIONS = 256;
const int MAX_ADMISSIONS = 256;
const long DISCOVER_MIN_INTERVAL = 400 * MS;

struct Introduction
{
	bool used;
	ulong pair;
	int a;
	int b;
	long expires;
}

struct Admission
{
	bool used;
	ulong id;          // server-assigned, sent to the recipient
	ulong request;     // publisher-chosen, idempotency key with the publisher
	int publisher;
	int recipient;
	ulong group;
	ulong replaces;    // grant retired on approval (replacement), or 0
	long expires;
}

struct DiscoveryCaps
{
	int outgoing;
	int incoming;
	int physical;
}

struct ServerDiscovery
{
	Rng rng;
	ulong next_pair;
	ulong next_admission;
	Introduction[MAX_INTRODUCTIONS] introductions;
	Admission[MAX_ADMISSIONS] admissions;
	int[MAX_SESSIONS] probes;
	long[MAX_SESSIONS] last_discover;
	DiscoveryCaps[MAX_SESSIONS] caps;
	SampleStats stats;
	long declined;
	long expired_introductions;
}

fn int ServerCore.grant_count(&self, int slot, bool outgoing)
{
	int n;
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (!g.used) continue;
		if (outgoing ? g.publisher == slot : g.subscriber == slot) n++;
	}
	foreach (&a : self.disc.admissions)
	{
		if (!a.used || a.replaces) continue;
		if (outgoing ? a.publisher == slot : a.recipient == slot) n++;
	}
	return n;
}

fn DiscoveryCaps ServerCore.caps_of(&self, int slot)
{
	DiscoveryCaps c = self.disc.caps[slot];
	if (!c.outgoing) c = { self.config.outgoing_cap, self.config.incoming_cap, self.config.physical_cap };
	return c;
}

fn bool server_feasible(void* context, int candidate)
{
	ServerCore* self = (ServerCore*)context;
	SessionRec* s = &self.sessions[candidate];
	if (!s.used || !(s.mode & MODE_PEERS) || !s.peer_port) return false;
	// Capacity information is advisory until admission.
	return self.grant_count(candidate, false) < self.caps_of(candidate).incoming;
}

fn void ServerCore.on_discovery_message(&self, int slot, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.DISCOVER:
			self.discover(slot, m, now);
		case MsgType.PROBE_ASK:
			self.introduce(slot, self.session_slot(m.f[0]), m.f[1], now);
		case MsgType.PROBE_DONE:
			self.probe_done(slot, m.f[0]);
		case MsgType.ADMIT_ASK:
			self.admit_ask(slot, m, now);
		case MsgType.ADMIT_REPLY:
			self.admit_reply(slot, m.f[0], m.f[1] != 0, now);
		case MsgType.REPORT:
			// Per-route aggregates are informational for the server.
			break;
		case MsgType.PEER_TIMING:
			// A publisher asks again for a candidate's RTT; shared only within a common group.
			int other = self.session_slot(m.f[0]);
			if (other < 0 || !self.index.shared_group(slot, other)) return;
			Msg timing = msg(MsgType.PEER_TIMING, m.f[0], (ulong)(self.sessions[other].rtt > 0 ? self.sessions[other].rtt : 0));
			self.send(slot, &timing);
		default:
			self.metrics.invalid++;
	}
}

fn void ServerCore.set_caps(&self, int slot, ulong packed)
{
	int outgoing = (int)(packed >> 16 & 0xFF);
	int incoming = (int)(packed >> 8 & 0xFF);
	int physical = (int)(packed & 0xFF);
	if (outgoing && incoming && physical) self.disc.caps[slot] = { outgoing, incoming, physical };
}

fn void ServerCore.discover(&self, int slot, Msg* m, long now)
{
	SessionRec* me = &self.sessions[slot];
	if (!(me.mode & MODE_PEERS)) return;
	// Rate-limited per session; the client jitters its timers as well.
	if (self.disc.last_discover[slot] && now - self.disc.last_discover[slot] < DISCOVER_MIN_INTERVAL) return;
	self.disc.last_discover[slot] = now;
	int[MAX_LIST] exclude;
	int excluded;
	for (int i = 0; i < m.list_len; i++)
	{
		int e = self.session_slot(m.list[i]);
		if (e >= 0) exclude[excluded++] = e;
	}
	int[MAX_LIST / 2] found;
	ulong[MAX_LIST / 2] groups;
	int count = sample(&self.index, &self.disc.rng, slot, (int)m.f[1], self.config.candidate_cap > MAX_LIST / 2 ? MAX_LIST / 2 : self.config.candidate_cap,
		exclude[:excluded], &server_feasible, self, found[..], groups[..], &self.disc.stats);
	Msg reply = msg(MsgType.CANDIDATES, m.f[0]);
	for (int i = 0; i < count; i++)
	{
		reply.list[reply.list_len++] = self.sessions[found[i]].id;
		reply.list[reply.list_len++] = groups[i];
	}
	self.send(slot, &reply);
	// Only the RTT estimates the publisher needs for these candidates are shared, after the
	// candidates themselves on the same ordered channel. Zero means unknown.
	for (int i = 0; i < count; i++)
	{
		Msg timing = msg(MsgType.PEER_TIMING, self.sessions[found[i]].id, (ulong)(self.sessions[found[i]].rtt > 0 ? self.sessions[found[i]].rtt : 0));
		self.send(slot, &timing);
	}
}

fn Introduction* ServerCore.introduction(&self, ulong pair)
{
	foreach (&i : self.disc.introductions) if (i.used && i.pair == pair) return i;
	return null;
}

// A paired introduction: a temporary probe slot is reserved at both endpoints, then each side
// learns the other's endpoint. Simultaneous proposals are serialised by unordered pair; the lower
// session ID initiates the physical connection, which never decides publication direction.
fn void ServerCore.introduce(&self, int slot, int partner, ulong group, long now)
{
	if (partner < 0 || partner == slot) return;
	SessionRec* a = &self.sessions[slot];
	SessionRec* b = &self.sessions[partner];
	bool relevant = self.index.generation(slot, group, ROLE_PUBLISH) && self.index.generation(partner, group, ROLE_SUBSCRIBE);
	foreach (&i : self.disc.introductions)
	{
		if (!i.used || !((i.a == slot && i.b == partner) || (i.a == partner && i.b == slot))) continue;
		// The unordered pair already has an introduction: repeat it to the requester.
		long left = i.expires - now;
		Msg again = msg(MsgType.INTRODUCTION, i.pair, b.id, b.ipv4, b.peer_port, (ulong)(left > 0 ? left / MS : 1), a.id < b.id ? 1 : 0);
		self.send(slot, &again);
		return;
	}
	Introduction* free_slot = null;
	foreach (&i : self.disc.introductions)
	{
		if (!i.used)
		{
			free_slot = i;
			break;
		}
	}
	if (!relevant || !(a.mode & MODE_PEERS) || !(b.mode & MODE_PEERS) || !a.peer_port || !b.peer_port || !free_slot ||
		self.disc.probes[slot] >= self.config.probe_budget || self.disc.probes[partner] >= self.config.probe_budget)
	{
		// A full or unsuitable recipient declines without disturbing existing traffic.
		self.disc.declined++;
		Msg declined = msg(MsgType.INTRODUCTION, 0, b.id, 0, 0, 0, 0);
		self.send(slot, &declined);
		return;
	}
	*free_slot = { .used = true, .pair = (self.run << 32) | ++self.disc.next_pair, .a = slot, .b = partner,
		.expires = now + self.config.probe_timeout };
	self.disc.probes[slot]++;
	self.disc.probes[partner]++;
	ulong expiry = (ulong)(self.config.probe_timeout / MS);
	Msg to_a = msg(MsgType.INTRODUCTION, free_slot.pair, b.id, b.ipv4, b.peer_port, expiry, a.id < b.id ? 1 : 0);
	Msg to_b = msg(MsgType.INTRODUCTION, free_slot.pair, a.id, a.ipv4, a.peer_port, expiry, b.id < a.id ? 1 : 0);
	self.send(slot, &to_a);
	self.send(partner, &to_b);
}

fn void ServerCore.release_introduction(&self, Introduction* i)
{
	if (!i.used) return;
	if (self.disc.probes[i.a] > 0) self.disc.probes[i.a]--;
	if (self.disc.probes[i.b] > 0) self.disc.probes[i.b]--;
	*i = {};
}

fn void ServerCore.probe_done(&self, int slot, ulong pair)
{
	Introduction* i = self.introduction(pair);
	if (i && (i.a == slot || i.b == slot)) self.release_introduction(i);
}

fn Admission* ServerCore.admission_by_request(&self, int publisher, ulong request)
{
	foreach (&a : self.disc.admissions) if (a.used && a.publisher == publisher && a.request == request) return a;
	return null;
}

fn void ServerCore.decline_admission(&self, int publisher, ulong request)
{
	Msg declined = msg(MsgType.ADMIT_REPLY, request, 0);
	self.send(publisher, &declined);
}

// Directional admission: memberships, capacities and scope are rechecked, reservations are
// serialised here and idempotent by request ID, the recipient accepts, then the grant is issued.
fn void ServerCore.admit_ask(&self, int slot, Msg* m, long now)
{
	ulong request = m.f[0];
	int recipient = self.session_slot(m.f[1]);
	ulong group = m.f[2];
	ulong replaces = (m.flags & 1) ? m.f[4] : 0;
	if (self.admission_by_request(slot, request)) return; // a repeat of a pending request
	if (recipient < 0 || recipient == slot || !self.index.generation(slot, group, ROLE_PUBLISH) ||
		!self.index.generation(recipient, group, ROLE_SUBSCRIBE))
	{
		self.decline_admission(slot, request);
		return;
	}
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (g.used && g.publisher == slot && g.subscriber == recipient && g.group == group)
		{
			Msg ok = msg(MsgType.ADMIT_REPLY, request, 1);
			self.send(slot, &ok);
			return;
		}
	}
	GrantRec* old = replaces ? self.find_grant(replaces) : null;
	if (replaces && (!old || old.publisher != slot)) replaces = 0;
	int outgoing = self.grant_count(slot, true) - (replaces ? 1 : 0);
	if (outgoing >= self.caps_of(slot).outgoing || self.grant_count(recipient, false) >= self.caps_of(recipient).incoming)
	{
		self.disc.declined++;
		self.decline_admission(slot, request);
		return;
	}
	foreach (&a : self.disc.admissions)
	{
		if (a.used) continue;
		*a = { .used = true, .id = (self.run << 32) | ++self.disc.next_admission, .request = request, .publisher = slot,
			.recipient = recipient, .group = group, .replaces = replaces, .expires = now + self.config.probe_timeout };
		Msg offer = msg(MsgType.ADMIT_OFFER, a.id, self.sessions[slot].id, group, m.f[3]);
		self.send(recipient, &offer);
		return;
	}
	self.decline_admission(slot, request);
}

fn void ServerCore.admit_reply(&self, int slot, ulong id, bool accept, long now)
{
	foreach (&a : self.disc.admissions)
	{
		if (!a.used || a.id != id || a.recipient != slot) continue;
		Admission admission = *a;
		*a = {};
		if (!accept)
		{
			self.disc.declined++;
			self.decline_admission(admission.publisher, admission.request);
			return;
		}
		// A replacement disables the old direction before enabling the new one.
		if (admission.replaces)
		{
			GrantRec* old = self.find_grant(admission.replaces);
			if (old) self.revoke(old, 6);
		}
		ulong grant = self.grant(admission.publisher, admission.recipient, admission.group, now);
		Msg reply = msg(MsgType.ADMIT_REPLY, admission.request, grant ? 1 : 0);
		self.send(admission.publisher, &reply);
		return;
	}
}

fn void ServerCore.service_discovery(&self, long now)
{
	foreach (&i : self.disc.introductions)
	{
		if (i.used && i.expires <= now)
		{
			self.disc.expired_introductions++;
			self.release_introduction(i);
		}
	}
	foreach (&a : self.disc.admissions)
	{
		if (!a.used || a.expires > now) continue;
		Admission expired = *a;
		*a = {};
		if (self.sessions[expired.publisher].used) self.decline_admission(expired.publisher, expired.request);
	}
}

fn void ServerCore.on_grant_removed(&self, GrantRec* g)
{
}

fn void ServerCore.forget_session_discovery(&self, int slot)
{
	foreach (&i : self.disc.introductions) if (i.used && (i.a == slot || i.b == slot)) self.release_introduction(i);
	foreach (&a : self.disc.admissions) if (a.used && (a.publisher == slot || a.recipient == slot)) *a = {};
	self.disc.probes[slot] = 0;
	self.disc.last_discover[slot] = 0;
	self.disc.caps[slot] = {};
}
