module lmp_full;

import lmp;
import std::core::mem;

// Bounded candidate discovery, introductions, peer hello, probing and admission.
//
// For each publisher, R is the logical set of interested recipients, D the bounded candidate
// table and N the active outgoing neighbourhood (N within D within R). R is never built: the
// server draws at most 4q random members of the publisher's groups' subscriber arrays, filters
// them and returns what it found, possibly fewer than asked. Endpoints are disclosed only after
// both sides agree to a probe, and data flows only after a server-issued directed grant.
//
// This module is the full-profile discovery policy. The core owns the shared protocol
// mechanics (introductions, probing, grants, memberships); the profile attaches through hooks.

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
	foreach (m : *mine) if (m.role == lmp::ROLE_PUBLISH) publications++;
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
			if (m.role != lmp::ROLE_PUBLISH) continue;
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
// Server side: sampling, paired introductions, admission and REPORT policy.

const int MAX_ADMISSIONS = 256;
const long DISCOVER_MIN_INTERVAL = 400 * lmp::MS;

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
	ServerCore* core;
	Rng rng;
	ulong next_admission;
	Admission[MAX_ADMISSIONS] admissions;
	long[lmp::MAX_SESSIONS] last_discover;
	DiscoveryCaps[lmp::MAX_SESSIONS] caps;
	SampleStats stats;
	long declined;
	long expired_introductions;
}

fn void server_message(void* context, ServerCore* core, int slot, Msg* m, long now)
{
	ServerDiscovery* self = (ServerDiscovery*)context;
	switch (m.type)
	{
		case MsgType.DISCOVER:
			self.discover(core, slot, m, now);
		case MsgType.PROBE_ASK:
			core.introduce(slot, core.session_slot(m.f[0]), m.f[1], now);
		case MsgType.ADMIT_ASK:
			self.admit_ask(core, slot, m, now);
		case MsgType.ADMIT_REPLY:
			self.admit_reply(core, slot, m.f[0], m.f[1] != 0, now);
		case MsgType.REPORT:
			// Per-route aggregates are informational for the server.
			break;
		default:
			core.metrics.invalid++;
	}
}

fn void server_service(void* context, ServerCore* core, long now)
{
	ServerDiscovery* self = (ServerDiscovery*)context;
	foreach (&a : self.admissions)
	{
		if (!a.used || a.expires > now) continue;
		Admission expired = *a;
		*a = {};
		if (core.sessions[expired.publisher].used) self.decline_admission(core, expired.publisher, expired.request);
	}
}

fn void server_caps(void* context, ServerCore* core, int slot, ulong packed)
{
	ServerDiscovery* self = (ServerDiscovery*)context;
	int outgoing = (int)(packed >> 16 & 0xFF);
	int incoming = (int)(packed >> 8 & 0xFF);
	int physical = (int)(packed & 0xFF);
	if (outgoing && incoming && physical) self.caps[slot] = { outgoing, incoming, physical };
}

fn void server_session_forget(void* context, ServerCore* core, int slot)
{
	ServerDiscovery* self = (ServerDiscovery*)context;
	foreach (&a : self.admissions) if (a.used && (a.publisher == slot || a.recipient == slot)) *a = {};
	self.last_discover[slot] = 0;
	self.caps[slot] = {};
}

fn void server_introduction_declined(void* context, ServerCore* core)
{
	ServerDiscovery* self = (ServerDiscovery*)context;
	self.declined++;
}

fn void server_introduction_expired(void* context, ServerCore* core)
{
	ServerDiscovery* self = (ServerDiscovery*)context;
	self.expired_introductions++;
}

fn void ServerDiscovery.init(&self, ServerCore* core)
{
	self.attach(core);
}

fn void ServerDiscovery.attach(&self, ServerCore* core)
{
	*self = { .core = core, .rng = { core.run * 0x9E3779B97F4A7C15 + 1 } };
	core.profile = {
		.context = self,
		.on_message = &server_message,
		.on_service = &server_service,
		.on_caps = &server_caps,
		.on_session_forget = &server_session_forget,
		.on_introduction_declined = &server_introduction_declined,
		.on_introduction_expired = &server_introduction_expired,
	};
}

fn int ServerDiscovery.grant_count(&self, ServerCore* core, int slot, bool outgoing)
{
	int n;
	for (int i = 0; i < lmp::MAX_GRANTS; i++)
	{
		GrantRec* g = &core.grants[i];
		if (!g.used) continue;
		if (outgoing ? g.publisher == slot : g.subscriber == slot) n++;
	}
	foreach (&a : self.admissions)
	{
		if (!a.used || a.replaces) continue;
		if (outgoing ? a.publisher == slot : a.recipient == slot) n++;
	}
	return n;
}

fn DiscoveryCaps ServerDiscovery.caps_of(&self, ServerCore* core, int slot)
{
	DiscoveryCaps c = self.caps[slot];
	if (!c.outgoing) c = { core.config.outgoing_cap, core.config.incoming_cap, core.config.physical_cap };
	return c;
}

fn bool server_feasible(void* context, int candidate)
{
	ServerDiscovery* self = (ServerDiscovery*)context;
	ServerCore* core = self.core;
	SessionRec* s = &core.sessions[candidate];
	if (!s.used || !(s.mode & lmp::MODE_PEERS) || !s.peer_port) return false;
	// Capacity information is advisory until admission.
	return self.grant_count(core, candidate, false) < self.caps_of(core, candidate).incoming;
}

fn void ServerDiscovery.discover(&self, ServerCore* core, int slot, Msg* m, long now)
{
	SessionRec* me = &core.sessions[slot];
	if (!(me.mode & lmp::MODE_PEERS)) return;
	// Rate-limited per session; the client jitters its timers as well.
	if (self.last_discover[slot] && now - self.last_discover[slot] < DISCOVER_MIN_INTERVAL) return;
	self.last_discover[slot] = now;
	int[lmp::MAX_LIST] exclude;
	int excluded;
	for (int i = 0; i < m.list_len; i++)
	{
		int e = core.session_slot(m.list[i]);
		if (e >= 0) exclude[excluded++] = e;
	}
	int[lmp::MAX_LIST / 2] found;
	ulong[lmp::MAX_LIST / 2] groups;
	int count = sample(&core.index, &self.rng, slot, (int)m.f[1], core.config.candidate_cap > lmp::MAX_LIST / 2 ? lmp::MAX_LIST / 2 : core.config.candidate_cap,
		exclude[:excluded], &server_feasible, self, found[..], groups[..], &self.stats);
	Msg reply = lmp::msg(MsgType.CANDIDATES, m.f[0]);
	for (int i = 0; i < count; i++)
	{
		reply.list[reply.list_len++] = core.sessions[found[i]].id;
		reply.list[reply.list_len++] = groups[i];
	}
	core.send(slot, &reply);
	// Only the RTT estimates the publisher needs for these candidates are shared, after the
	// candidates themselves on the same ordered channel. Zero means unknown.
	for (int i = 0; i < count; i++)
	{
		Msg timing = lmp::msg(MsgType.PEER_TIMING, core.sessions[found[i]].id, (ulong)(core.sessions[found[i]].rtt > 0 ? core.sessions[found[i]].rtt : 0));
		core.send(slot, &timing);
	}
}

fn Admission* ServerDiscovery.admission_by_request(&self, int publisher, ulong request)
{
	foreach (&a : self.admissions) if (a.used && a.publisher == publisher && a.request == request) return a;
	return null;
}

fn void ServerDiscovery.decline_admission(&self, ServerCore* core, int publisher, ulong request)
{
	Msg declined = lmp::msg(MsgType.ADMIT_REPLY, request, 0);
	core.send(publisher, &declined);
}

// Directional admission: memberships, capacities and scope are rechecked, reservations are
// serialised here and idempotent by request ID, the recipient accepts, then the grant is issued.
fn void ServerDiscovery.admit_ask(&self, ServerCore* core, int slot, Msg* m, long now)
{
	ulong request = m.f[0];
	int recipient = core.session_slot(m.f[1]);
	ulong group = m.f[2];
	ulong replaces = (m.flags & 1) ? m.f[4] : 0;
	if (self.admission_by_request(slot, request)) return; // a repeat of a pending request
	if (recipient < 0 || recipient == slot || !core.index.generation(slot, group, lmp::ROLE_PUBLISH) ||
		!core.index.generation(recipient, group, lmp::ROLE_SUBSCRIBE))
	{
		self.decline_admission(core, slot, request);
		return;
	}
	for (int i = 0; i < lmp::MAX_GRANTS; i++)
	{
		GrantRec* g = &core.grants[i];
		if (g.used && g.publisher == slot && g.subscriber == recipient && g.group == group)
		{
			Msg ok = lmp::msg(MsgType.ADMIT_REPLY, request, 1);
			core.send(slot, &ok);
			return;
		}
	}
	GrantRec* old = replaces ? core.find_grant(replaces) : null;
	if (replaces && (!old || old.publisher != slot)) replaces = 0;
	int outgoing = self.grant_count(core, slot, true) - (replaces ? 1 : 0);
	if (outgoing >= self.caps_of(core, slot).outgoing || self.grant_count(core, recipient, false) >= self.caps_of(core, recipient).incoming)
	{
		self.declined++;
		self.decline_admission(core, slot, request);
		return;
	}
	foreach (&a : self.admissions)
	{
		if (a.used) continue;
		*a = { .used = true, .id = (core.run << 32) | ++self.next_admission, .request = request, .publisher = slot,
			.recipient = recipient, .group = group, .replaces = replaces, .expires = now + core.config.probe_timeout };
		Msg offer = lmp::msg(MsgType.ADMIT_OFFER, a.id, core.sessions[slot].id, group, m.f[3]);
		core.send(recipient, &offer);
		return;
	}
	self.decline_admission(core, slot, request);
}

fn void ServerDiscovery.admit_reply(&self, ServerCore* core, int slot, ulong id, bool accept, long now)
{
	foreach (&a : self.admissions)
	{
		if (!a.used || a.id != id || a.recipient != slot) continue;
		Admission admission = *a;
		*a = {};
		if (!accept)
		{
			self.declined++;
			self.decline_admission(core, admission.publisher, admission.request);
			return;
		}
		// A replacement disables the old direction before enabling the new one.
		if (admission.replaces)
		{
			GrantRec* old = core.find_grant(admission.replaces);
			if (old) core.revoke(old, 6);
		}
		ulong grant = core.grant(admission.publisher, admission.recipient, admission.group, now);
		Msg reply = lmp::msg(MsgType.ADMIT_REPLY, admission.request, grant ? 1 : 0);
		core.send(admission.publisher, &reply);
		return;
	}
}
