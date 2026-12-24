module lmp;

import std::core::mem;
import std::io;

// Server side of LMP: sessions, the membership index, the stream registry, authoritative
// ordering and decisions, grants and (in server-relayed preview mode) relaying. The server is the
// only party that can commit state, assign revisions, grant membership or issue grants.

const int MAX_SESSIONS = 256;
const int MAX_STREAMS = 64;
const int MAX_STREAM_GROUPS = 32;
const int MAX_GRANTS = 1024;
const int BASELINE_LIMIT = 64 * 1024;
const int BASELINE_CHUNK = 1000;

const char MODE_RELAY = 1;   // HELLO flag: wants server-relayed previews
const char MODE_PEERS = 2;   // HELLO flag: takes part in peer discovery

const int REJECT_APPLICATION = 1;
const int REJECT_TRANSFORM_TOO_LARGE = 2;
const int REJECT_TOO_LARGE = 3;

struct Decision
{
	Outcome outcome;
	int reason;
	char[] bytes; // canonical bytes for TRANSFORMED (ACCEPTED uses the submitted bytes)
}

alias DecideFn = fn Decision(void* context, ulong stream, OpId id, char[] payload, char[] scratch);
alias BaselineFn = fn int(void* context, ulong stream, char[] out);
alias AuthorizeFn = fn bool(void* context, ulong session, ulong group, char role);

struct ServerApp
{
	void* context;
	DecideFn decide;
	BaselineFn baseline;
	AuthorizeFn authorize;
}

struct CachedDecision
{
	ulong sequence;
	Outcome outcome;
	int reason;
	ulong revision;
	char[] bytes;
}

struct PublisherState
{
	int session;          // session slot
	ulong resolved;       // every sequence at or below is decided
	CachedDecision* cache; // DECISION_CACHE entries indexed by sequence % DECISION_CACHE
}

struct StreamRec
{
	bool used;
	ulong id;
	Policy policy;
	int payload_bound;
	int element_size;     // COVERED fixed element size when registered, 0 = any
	ulong[MAX_STREAM_GROUPS] groups;
	int group_count;
	ulong revision;
	PublisherState[MAX_SESSIONS] publishers;
	int publisher_count;
}

struct SessionRec
{
	bool used;
	ulong id;
	int conn;
	int player;
	uint ipv4;
	ushort port;          // observed upstream port
	ushort peer_port;     // peer host port the client reports
	char mode;
	long rtt;             // client-reported RTT to the server, microseconds
	bool hello;           // the client introduced itself and was welcomed
	ulong[MAX_STREAMS] publication_group; // per stream slot: the current publication group
	// Direct-preview profile state.
	bool operations_offered;
	ulong operation;        // newest submitted decided operation sequence
	int operation_kind;
	bool undecided;
	ulong operation_revision;
	int outgoing_cap;       // client caps from HELLO
	int incoming_cap;
	int physical_cap;
}

struct GrantRec
{
	bool used;
	ulong id;
	int publisher;
	int subscriber;
	ulong group;
	ulong publisher_generation;
	ulong subscriber_generation;
	long lease_until;
}

struct ServerMetrics
{
	long submissions;
	long accepted;
	long transformed;
	long rejected;
	long repeats;
	long resyncs;
	long invalid;
	long relayed;
	long grants;
	long revocations;
	long transfers;
	long introductions;
	long declined;
	long coverage;
}

const int MAX_INTRODUCTIONS = 256;

// A server-issued paired introduction: a temporary probe slot is reserved at both endpoints
// until they finish probing, the client reports PROBE_DONE, or it expires.
struct Introduction
{
	bool used;
	ulong pair;
	int a;
	int b;
	long expires;
}

alias ServerProfileMessageFn = fn void(void* context, ServerCore* core, int slot, Msg* m, long now);
alias ServerProfileServiceFn = fn void(void* context, ServerCore* core, long now);
alias ServerProfileCapsFn = fn void(void* context, ServerCore* core, int slot, ulong packed);
alias ServerProfileSlotFn = fn void(void* context, ServerCore* core, int slot);
alias ServerProfileSimpleFn = fn void(void* context, ServerCore* core);

// Profile hook boundary. The full discovery profile installs these; a core-only driver leaves
// them empty and uses the core's explicit membership, introduction and grant primitives.
struct ServerProfile
{
	void* context;
	ServerProfileMessageFn on_message;
	ServerProfileServiceFn on_service;
	ServerProfileCapsFn on_caps;
	ServerProfileSlotFn on_session_forget;
	ServerProfileSimpleFn on_introduction_declined;
	ServerProfileSimpleFn on_introduction_expired;
}

const int MAX_MEASURED_PAIRS = 256;

struct PairMeasurement
{
	bool used;
	ulong pair;
	int a;
	int b;
	long rtt;
	bool ok;
	long expires;
}

struct ServerCore
{
	Config config;
	ulong run;              // per-run nonce: session and stream IDs are scoped to one server run
	ulong next_session;
	ulong next_grant;
	SessionRec[MAX_SESSIONS] sessions;
	StreamRec*[MAX_STREAMS] streams;
	int stream_count;
	GrantRec* grants;
	Index index;
	Outbox outbox;
	ServerApp app;
	ServerMetrics metrics;
	long processing_delay; // configured processing delay, advertised in SERVER_TIMING
	long server_wait;      // measured mean wait for simulation and dispatch, advertised
	char[MAX_PAYLOAD] scratch;
	char* baseline_buffer;
	Introduction[MAX_INTRODUCTIONS] introductions;
	int[MAX_SESSIONS] probes;
	ulong next_pair;
	ServerProfile profile;
	// Direct-preview profile state.
	bool relay_enabled;
	bool paused;
	PairMeasurement[MAX_MEASURED_PAIRS] measurements;
	int measurement_count;
}

fn void ServerCore.init(&self, Config config, ulong run, ServerApp app)
{
	*self = { .config = config, .run = run, .app = app, .relay_enabled = true };
	self.index.init();
	self.outbox.init(8192);
	self.grants = mem::new_array(GrantRec, MAX_GRANTS).ptr;
	self.baseline_buffer = mem::malloc(BASELINE_LIMIT);
}

fn void ServerCore.free(&self)
{
	for (int i = 0; i < self.stream_count; i++)
	{
		StreamRec* s = self.streams[i];
		for (int p = 0; p < s.publisher_count; p++) self.free_cache(&s.publishers[p]);
		mem::free(s);
	}
	self.index.free();
	self.outbox.free();
	mem::free(self.grants);
	mem::free(self.baseline_buffer);
}

fn void ServerCore.free_cache(&self, PublisherState* p)
{
	if (!p.cache) return;
	for (int i = 0; i < DECISION_CACHE; i++) if (p.cache[i].bytes.len) mem::free(p.cache[i].bytes.ptr);
	mem::free(p.cache);
	p.cache = null;
}

// Registers a stream. Ordered (decided) streams permit exactly one group in v1, so that revisions
// stay contiguous for every subscriber; COVERED and preview-only streams may span groups. A COVERED
// stream may declare a fixed element size; batches on it must then use exactly that size.
fn bool ServerCore.register_stream(&self, ulong id, Policy policy, ulong[] groups, int payload_bound = MAX_PAYLOAD,
	int element_size = 0)
{
	if (!id || self.stream_count == MAX_STREAMS || groups.len > MAX_STREAM_GROUPS) return false;
	if (policy.ordinal > Policy.COVERED.ordinal) return false;
	if (element_size)
	{
		if (policy != Policy.COVERED || element_size < 0 || element_size > COVERED_ELEMENT) return false;
		if (payload_bound < element_size) return false;
	}
	if (!self.config.direct_preview)
	{
		if (!groups.len) return false;
		if (policy.decided() && groups.len != 1) return false;
	}
	if (payload_bound <= 0 || payload_bound > MAX_PAYLOAD) return false;
	if (self.stream(id)) return false;
	StreamRec* s = mem::new(StreamRec);
	*s = { .used = true, .id = id, .policy = policy, .payload_bound = payload_bound,
		.element_size = element_size, .group_count = (int)groups.len };
	s.groups[:groups.len] = groups[..];
	self.streams[self.stream_count++] = s;
	return true;
}

fn StreamRec* ServerCore.stream(&self, ulong id)
{
	for (int i = 0; i < self.stream_count; i++) if (self.streams[i].id == id) return self.streams[i];
	return null;
}

fn int ServerCore.stream_slot(&self, ulong id)
{
	for (int i = 0; i < self.stream_count; i++) if (self.streams[i].id == id) return i;
	return -1;
}

fn bool StreamRec.permits(&self, ulong group)
{
	if (self.group_count == 0) return true;
	for (int i = 0; i < self.group_count; i++) if (self.groups[i] == group) return true;
	return false;
}

fn int ServerCore.session_slot(&self, ulong id)
{
	if (!id) return -1;
	for (int i = 0; i < MAX_SESSIONS; i++) if (self.sessions[i].used && self.sessions[i].id == id) return i;
	return -1;
}

fn int ServerCore.slot_of_conn(&self, int conn)
{
	for (int i = 0; i < MAX_SESSIONS; i++) if (self.sessions[i].used && self.sessions[i].conn == conn) return i;
	return -1;
}

fn ulong ServerCore.session_id(&self, int slot) => slot >= 0 && slot < MAX_SESSIONS && self.sessions[slot].used ? self.sessions[slot].id : 0;

// A transport connection joined. Every join gets a fresh 64-bit incarnation scoped to this run.
fn ulong ServerCore.on_connect(&self, int conn, int player, uint ipv4, ushort port)
{
	for (int i = 0; i < MAX_SESSIONS; i++)
	{
		if (self.sessions[i].used) continue;
		ulong id = (self.run << 32) | ++self.next_session;
		self.sessions[i] = { .used = true, .id = id, .conn = conn, .player = player, .ipv4 = ipv4, .port = port };
		return id;
	}
	return 0;
}

// A transport connection closed or was dropped: invalidate all routes and memberships.
fn void ServerCore.on_disconnect(&self, int conn, long now)
{
	int slot = self.slot_of_conn(conn);
	if (slot < 0) return;
	if (self.config.direct_preview)
	{
		self.direct_disconnect(slot, now);
		return;
	}
	self.announce(slot, false);
	self.revoke_session(slot, 1);
	self.forget_session_introductions(slot);
	self.index.remove_session(slot);
	for (int i = 0; i < self.stream_count; i++)
	{
		StreamRec* s = self.streams[i];
		for (int p = 0; p < s.publisher_count; p++)
		{
			if (s.publishers[p].session != slot) continue;
			self.free_cache(&s.publishers[p]);
			s.publishers[p] = s.publishers[--s.publisher_count];
			break;
		}
	}
	self.sessions[slot] = {};
}

// Binds the application's player ID to the session incarnation for every client, so previews
// (keyed by session) and snapshots (keyed by player) refer to the same participant.
fn void ServerCore.announce(&self, int slot, bool present)
{
	SessionRec* s = &self.sessions[slot];
	ulong bits = present ? (self.config.direct_preview ? self.direct_present(slot) : 1) : 0;
	Msg m = msg(MsgType.PLAYER, s.id, (ulong)s.player, bits);
	for (int i = 0; i < MAX_SESSIONS; i++)
	{
		if (!self.sessions[i].used || i == slot) continue;
		if (self.config.direct_preview && !self.sessions[i].hello) continue;
		self.send(i, &m);
		if (present)
		{
			ulong other_bits = self.config.direct_preview ? self.direct_present(i) : 1;
			Msg other = msg(MsgType.PLAYER, self.sessions[i].id, (ulong)self.sessions[i].player, other_bits);
			self.send(slot, &other);
		}
	}
}

fn void ServerCore.send(&self, int slot, Msg* m)
{
	if (slot < 0 || !self.sessions[slot].used) return;
	if (self.config.direct_preview && !self.sessions[slot].hello) return;
	(void)self.outbox.push(self.sessions[slot].conn, m);
}

fn void ServerCore.welcome(&self, int slot)
{
	SessionRec* s = &self.sessions[slot];
	Msg m = msg(MsgType.WELCOME, s.id, (ulong)s.player, s.ipv4, s.port);
	self.send(slot, &m);
}

// Bytes received from a client's upstream connection.
fn void ServerCore.on_receive(&self, int conn, int channel, char[] bytes, long now)
{
	int slot = self.slot_of_conn(conn);
	Msg m;
	if (slot < 0 || !decode(bytes, channel, &m))
	{
		self.metrics.invalid++;
		return;
	}
	if (self.config.direct_preview)
	{
		if (m.type != MsgType.HELLO && !self.sessions[slot].hello)
		{
			self.metrics.invalid++;
			return;
		}
		self.direct_on_receive(slot, &m, now);
		return;
	}
	switch (m.type)
	{
		case MsgType.HELLO:
			self.sessions[slot].mode = (char)m.f[0];
			self.sessions[slot].peer_port = (ushort)m.f[1];
			if (self.profile.on_caps) self.profile.on_caps(self.profile.context, self, slot, m.f[2]);
			self.sessions[slot].hello = true;
			self.welcome(slot);
		case MsgType.SUBSCRIBE:
			self.subscribe(slot, m.f[0], (char)m.f[1], now);
		case MsgType.UNSUBSCRIBE:
			self.unsubscribe(slot, m.f[0], (char)m.f[1], now);
		case MsgType.SUBMIT:
			self.submit(slot, &m, now);
		case MsgType.RECOVERY:
			StreamRec* s = self.stream(m.f[0]);
			if (s && self.index.generation(slot, s.groups[0], ROLE_SUBSCRIBE)) self.send_baseline(slot, s);
		case MsgType.RENEW:
			for (int i = 0; i < m.list_len; i++) self.renew(slot, m.list[i], now);
		case MsgType.RELEASE:
			self.release_grant(slot, m.f[0], now);
		case MsgType.RTT_REPORT:
			self.sessions[slot].rtt = (long)m.f[0];
		case MsgType.PROBE_DONE:
			self.probe_done(slot, m.f[0]);
		case MsgType.PEER_TIMING:
			// A publisher asks again for a candidate's RTT; shared only within a common group.
			int other = self.session_slot(m.f[0]);
			if (other >= 0 && self.index.shared_group(slot, other))
			{
				Msg timing = msg(MsgType.PEER_TIMING, m.f[0], (ulong)(self.sessions[other].rtt > 0 ? self.sessions[other].rtt : 0));
				self.send(slot, &timing);
			}
		default:
			if (self.profile.on_message)
			{
				self.profile.on_message(self.profile.context, self, slot, &m, now);
			}
			else
			{
				self.metrics.invalid++;
			}
	}
}

fn void ServerCore.subscribe(&self, int slot, ulong group, char role, long now)
{
	ulong session = self.sessions[slot].id;
	if ((role != ROLE_PUBLISH && role != ROLE_SUBSCRIBE) || !group ||
		(self.app.authorize && !self.app.authorize(self.app.context, session, group, role)))
	{
		Msg denied = msg(MsgType.SUBSCRIPTION, group, role, 0, 1);
		self.send(slot, &denied);
		return;
	}
	bool had = self.index.generation(slot, group, role) != 0;
	ulong generation = self.index.add(slot, group, role);
	if (!generation)
	{
		Msg denied = msg(MsgType.SUBSCRIPTION, group, role, 0, 1);
		self.send(slot, &denied);
		return;
	}
	if (had) self.revoke_membership(slot, group, role);
	Msg ok = msg(MsgType.SUBSCRIPTION, group, role, generation, 0);
	self.send(slot, &ok);
	for (int i = 0; i < self.stream_count; i++)
	{
		StreamRec* s = self.streams[i];
		if (!s.permits(group)) continue;
		self.send_stream_info(slot, s);
		if (role == ROLE_SUBSCRIBE)
		{
			if (s.policy.decided()) self.send_baseline(slot, s);
		}
		else
		{
			self.sessions[slot].publication_group[i] = group;
			if (s.policy.decided())
			{
				PublisherState* p = self.publisher(s, slot, true);
				// Subscribers learn the new publisher's coverage before its first preview.
				Msg cov = msg(MsgType.COVERAGE, s.id, session, p ? p.resolved : 0);
				foreach (sub : self.index.subscribers(group)) if (sub != slot) self.send(sub, &cov);
			}
		}
	}
}

fn void ServerCore.send_stream_info(&self, int slot, StreamRec* s)
{
	Msg info = msg(MsgType.STREAM, s.id, s.policy.ordinal, (ulong)s.payload_bound);
	info.list_len = s.group_count > MAX_LIST ? MAX_LIST : s.group_count;
	for (int g = 0; g < info.list_len; g++) info.list[g] = s.groups[g];
	self.send(slot, &info);
}

fn void ServerCore.unsubscribe(&self, int slot, ulong group, char role, long now)
{
	if (!self.index.remove(slot, group, role)) return;
	self.revoke_membership(slot, group, role);
	Msg removed = msg(MsgType.SUBSCRIPTION, group, role, 0, 2);
	self.send(slot, &removed);
}

// Grants are retired when either side loses the membership they were issued for.
fn void ServerCore.revoke_membership(&self, int slot, ulong group, char role)
{
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (!g.used || g.group != group) continue;
		if ((role == ROLE_PUBLISH && g.publisher == slot) || (role == ROLE_SUBSCRIBE && g.subscriber == slot))
		{
			self.revoke(g, 2);
		}
	}
}

fn void ServerCore.revoke_session(&self, int slot, int reason)
{
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (g.used && (g.publisher == slot || g.subscriber == slot)) self.revoke(g, reason);
	}
}

fn void ServerCore.revoke(&self, GrantRec* g, int reason)
{
	Msg m = msg(MsgType.REVOKE, g.id, (ulong)reason);
	if (self.sessions[g.publisher].used) self.send(g.publisher, &m);
	if (self.sessions[g.subscriber].used) self.send(g.subscriber, &m);
	*g = {};
	self.metrics.revocations++;
}

fn PublisherState* ServerCore.publisher(&self, StreamRec* s, int slot, bool create)
{
	for (int i = 0; i < s.publisher_count; i++) if (s.publishers[i].session == slot) return &s.publishers[i];
	if (!create || s.publisher_count == MAX_SESSIONS) return null;
	PublisherState* p = &s.publishers[s.publisher_count++];
	*p = { .session = slot, .cache = mem::new_array(CachedDecision, DECISION_CACHE).ptr };
	return p;
}

// Ordered submissions: consecutive per publisher and stream on the reliable channel, deduplicated
// by operation ID, answered idempotently from the decision cache.
fn void ServerCore.submit(&self, int slot, Msg* m, long now)
{
	self.metrics.submissions++;
	OpId id = { m.f[0], m.f[1], m.f[2] };
	StreamRec* s = self.stream(id.stream);
	ulong session = self.sessions[slot].id;
	if (id.session != session || !s || !s.policy.decided() || !id.sequence)
	{
		self.metrics.invalid++;
		return;
	}
	ulong group = s.groups[0];
	if (!self.index.generation(slot, group, ROLE_PUBLISH))
	{
		self.metrics.invalid++;
		return;
	}
	PublisherState* p = self.publisher(s, slot, true);
	if (!p) return;
	if (id.sequence <= p.resolved)
	{
		CachedDecision* c = &p.cache[id.sequence % DECISION_CACHE];
		if (c.sequence == id.sequence)
		{
			self.metrics.repeats++;
			self.answer_publisher(slot, s, id, c);
		}
		else
		{
			self.resync(slot, s, p);
		}
		return;
	}
	if (id.sequence != p.resolved + 1)
	{
		self.resync(slot, s, p);
		return;
	}
	Decision d;
	if (m.payload.len > s.payload_bound)
	{
		d = { .outcome = Outcome.REJECTED, .reason = REJECT_TOO_LARGE };
	}
	else if (self.app.decide)
	{
		d = self.app.decide(self.app.context, s.id, id, m.payload, self.scratch[..]);
	}
	else
	{
		d = { .outcome = Outcome.ACCEPTED };
	}
	char[] canonical = d.outcome == Outcome.TRANSFORMED ? d.bytes : m.payload;
	if (d.outcome != Outcome.REJECTED && canonical.len > s.payload_bound)
	{
		io::eprintfn("lmp: transform of %d:%d exceeds the stream payload bound; rejected", id.stream, id.sequence);
		d = { .outcome = Outcome.REJECTED, .reason = REJECT_TRANSFORM_TOO_LARGE };
	}
	CachedDecision* c = &p.cache[id.sequence % DECISION_CACHE];
	if (c.bytes.len) mem::free(c.bytes.ptr);
	*c = { .sequence = id.sequence, .outcome = d.outcome, .reason = d.reason };
	p.resolved = id.sequence;
	if (d.outcome == Outcome.REJECTED)
	{
		self.metrics.rejected++;
		// The publisher and every current subscriber that may hold a preview learn of it.
		Msg r = msg(MsgType.REJECT, id.session, id.stream, id.sequence, (ulong)d.reason);
		bool publisher_told;
		foreach (sub : self.index.subscribers(group))
		{
			self.send(sub, &r);
			if (sub == slot) publisher_told = true;
		}
		if (!publisher_told) self.send(slot, &r);
		return;
	}
	if (d.outcome == Outcome.TRANSFORMED)
	{
		self.metrics.transformed++;
	}
	else
	{
		self.metrics.accepted++;
	}
	c.revision = ++s.revision;
	if (canonical.len)
	{
		char* copy = mem::malloc(canonical.len);
		mem::copy(copy, canonical.ptr, canonical.len);
		c.bytes = copy[:canonical.len];
	}
	Msg e = msg(MsgType.CANONICAL, c.revision, d.outcome.ordinal, id.session, id.stream, id.sequence);
	e.payload = c.bytes;
	bool publisher_told;
	foreach (sub : self.index.subscribers(group))
	{
		self.send(sub, &e);
		if (sub == slot) publisher_told = true;
	}
	// The publisher hears its own decision exactly once even if it also subscribes.
	if (!publisher_told) self.send(slot, &e);
}

fn void ServerCore.answer_publisher(&self, int slot, StreamRec* s, OpId id, CachedDecision* c)
{
	if (c.outcome == Outcome.REJECTED)
	{
		Msg r = msg(MsgType.REJECT, id.session, id.stream, id.sequence, (ulong)c.reason);
		self.send(slot, &r);
		return;
	}
	Msg e = msg(MsgType.CANONICAL, c.revision, c.outcome.ordinal, id.session, id.stream, id.sequence);
	e.payload = c.bytes;
	self.send(slot, &e);
}

fn void ServerCore.resync(&self, int slot, StreamRec* s, PublisherState* p)
{
	self.metrics.resyncs++;
	Msg m = msg(MsgType.RESYNC, s.id, p.resolved);
	self.send(slot, &m);
}

// A complete baseline: the application's state at the current revision, chunked on the reliable
// control channel, with the coverage of every publisher it settles.
fn void ServerCore.send_baseline(&self, int slot, StreamRec* s)
{
	int length = self.app.baseline ? self.app.baseline(self.app.context, s.id, self.baseline_buffer[:BASELINE_LIMIT]) : 0;
	if (length < 0 || length > BASELINE_LIMIT) length = 0;
	ulong generation = self.index.generation(slot, s.groups[0], ROLE_SUBSCRIBE);
	Msg begin = msg(MsgType.BASELINE_BEGIN, s.id, s.revision, generation, (ulong)length);
	self.send(slot, &begin);
	int chunks;
	for (int at = 0; at < length; at += BASELINE_CHUNK)
	{
		int size = length - at < BASELINE_CHUNK ? length - at : BASELINE_CHUNK;
		Msg chunk = msg(MsgType.BASELINE_CHUNK, s.id, (ulong)chunks++);
		chunk.payload = self.baseline_buffer[at:size];
		self.send(slot, &chunk);
	}
	for (int i = 0; i < s.publisher_count; i++)
	{
		Msg cov = msg(MsgType.COVERAGE, s.id, self.sessions[s.publishers[i].session].id, s.publishers[i].resolved);
		self.send(slot, &cov);
	}
	Msg end = msg(MsgType.BASELINE_END, s.id, s.revision, (ulong)chunks);
	self.send(slot, &end);
}

// Issues a directed grant for publisher -> subscriber previews in one group. Admission (M3)
// decides when; this only checks that both memberships exist and records the lease.
fn ulong ServerCore.grant(&self, int publisher, int subscriber, ulong group, long now)
{
	if (publisher == subscriber) return 0;
	if (self.config.direct_preview)
	{
		if (self.paused) return 0;
		for (int i = 0; i < MAX_GRANTS; i++)
		{
			GrantRec* g = &self.grants[i];
			if (g.used && g.publisher == publisher && g.subscriber == subscriber && g.group == group) return g.id;
		}
	}
	ulong pub_gen = self.index.generation(publisher, group, ROLE_PUBLISH);
	ulong sub_gen = self.index.generation(subscriber, group, ROLE_SUBSCRIBE);
	if (!pub_gen || !sub_gen) return 0;
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (g.used) continue;
		*g = { .used = true, .id = (self.run << 32) | ++self.next_grant, .publisher = publisher, .subscriber = subscriber,
			.group = group, .publisher_generation = pub_gen, .subscriber_generation = sub_gen,
			.lease_until = now + self.config.lease };
		Msg m = msg(MsgType.GRANT, g.id, self.sessions[publisher].id, self.sessions[subscriber].id, group, pub_gen, sub_gen,
			(ulong)(self.config.lease / MS));
		self.send(publisher, &m);
		self.send(subscriber, &m);
		self.metrics.grants++;
		return g.id;
	}
	return 0;
}

fn GrantRec* ServerCore.find_grant(&self, ulong id)
{
	if (!id) return null;
	for (int i = 0; i < MAX_GRANTS; i++) if (self.grants[i].used && self.grants[i].id == id) return &self.grants[i];
	return null;
}

fn void ServerCore.renew(&self, int slot, ulong id, long now)
{
	GrantRec* g = self.find_grant(id);
	if (!g || (g.publisher != slot && g.subscriber != slot)) return;
	g.lease_until = now + self.config.lease;
}

fn void ServerCore.release_grant(&self, int slot, ulong id, long now)
{
	GrantRec* g = self.find_grant(id);
	if (!g || (g.publisher != slot && g.subscriber != slot)) return;
	self.revoke(g, 3);
}

// Moves a publisher's publication group for a stream (COVERED movement between cells). Active
// recipients that still subscribe to the new group keep their route through a grant transfer;
// the others lose the grant. Returns the new publication generation, or 0.
fn ulong ServerCore.move_publication(&self, int slot, ulong stream, ulong from, ulong to, long now)
{
	int index = self.stream_slot(stream);
	if (index < 0 || !self.streams[index].permits(to)) return 0;
	if (from == to) return self.index.generation(slot, to, ROLE_PUBLISH);
	ulong generation = self.index.add(slot, to, ROLE_PUBLISH);
	if (!generation) return 0;
	self.sessions[slot].publication_group[index] = to;
	Msg ok = msg(MsgType.SUBSCRIPTION, to, ROLE_PUBLISH, generation, 0);
	self.send(slot, &ok);
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (!g.used || g.publisher != slot || g.group != from) continue;
		ulong sub_gen = self.index.generation(g.subscriber, to, ROLE_SUBSCRIBE);
		if (!sub_gen)
		{
			self.revoke(g, 4);
			continue;
		}
		ulong old = g.id;
		g.id = (self.run << 32) | ++self.next_grant;
		g.group = to;
		g.publisher_generation = generation;
		g.subscriber_generation = sub_gen;
		Msg t = msg(MsgType.GRANT_TRANSFER, old, g.id, to, generation);
		self.send(g.publisher, &t);
		self.send(g.subscriber, &t);
		self.metrics.transfers++;
	}
	if (from && self.index.remove(slot, from, ROLE_PUBLISH))
	{
		Msg removed = msg(MsgType.SUBSCRIPTION, from, ROLE_PUBLISH, 0, 2);
		self.send(slot, &removed);
	}
	return generation;
}

// Server-relayed preview mode: forward a COVERED batch to the publisher's current audience as
// soon as it arrives, before simulation, snapshot or processing delay. Relayed previews carry no
// authority; they are previews that took the indirect path.
fn void ServerCore.relay(&self, int slot, ulong stream, ulong newest, int element, char[] payload)
{
	if (self.config.direct_preview)
	{
		if (!self.relay_enabled || self.paused || slot < 0 || slot >= MAX_SESSIONS ||
			!self.sessions[slot].used || !self.sessions[slot].hello) return;
		StreamRec* st = self.stream(stream);
		if (!st || st.policy != Policy.COVERED)
		{
			self.metrics.invalid++;
			return;
		}
		if (!newest || element <= 0 || element > COVERED_ELEMENT || !payload.len || payload.len % element != 0 ||
			payload.len > st.payload_bound || (st.element_size && element != st.element_size))
		{
			self.metrics.invalid++;
			return;
		}
		SessionRec* p = &self.sessions[slot];
		Msg m = msg(MsgType.RELAY, p.id, stream, newest);
		m.flags = (char)(0x80 | element);
		m.payload = payload;
		foreach (sub : self.index.subscribers(p.id))
		{
			if (sub == slot || !self.sessions[sub].used) continue;
			if (!(self.sessions[sub].mode & MODE_RELAY)) continue;
			self.send(sub, &m);
			self.metrics.relayed++;
		}
		return;
	}
	int index = self.stream_slot(stream);
	if (index < 0) return;
	ulong group = self.sessions[slot].publication_group[index];
	if (!group) return;
	Msg m = msg(MsgType.RELAY, self.sessions[slot].id, stream, newest);
	m.flags = (char)(0x80 | element);
	m.payload = payload;
	foreach (sub : self.index.subscribers(group))
	{
		if (sub == slot || !(self.sessions[sub].mode & MODE_RELAY)) continue;
		self.send(sub, &m);
		self.metrics.relayed++;
	}
}

// Paired client introductions are shared mechanics: policy decides which pair to introduce, the
// core reserves probe slots, sends both endpoints' views and expires the record on completion or
// timeout. Simultaneous proposals are serialised by unordered pair; the lower session ID initiates
// the physical connection, which never decides publication direction.
fn Introduction* ServerCore.introduction(&self, ulong pair)
{
	foreach (&i : self.introductions) if (i.used && i.pair == pair) return i;
	return null;
}

fn void ServerCore.introduce(&self, int slot, int partner, ulong group, long now)
{
	if (partner < 0 || partner == slot) return;
	if (self.config.direct_preview)
	{
		(void)self.introduce_direct(slot, partner, group, now);
		return;
	}
	SessionRec* a = &self.sessions[slot];
	SessionRec* b = &self.sessions[partner];
	bool relevant = self.index.generation(slot, group, ROLE_PUBLISH) && self.index.generation(partner, group, ROLE_SUBSCRIBE);
	foreach (&i : self.introductions)
	{
		if (!i.used || !((i.a == slot && i.b == partner) || (i.a == partner && i.b == slot))) continue;
		// The unordered pair already has an introduction: repeat it to the requester.
		long left = i.expires - now;
		Msg again = msg(MsgType.INTRODUCTION, i.pair, b.id, b.ipv4, b.peer_port, (ulong)(left > 0 ? left / MS : 1), a.id < b.id ? 1 : 0);
		self.send(slot, &again);
		return;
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
	if (!relevant || !(a.mode & MODE_PEERS) || !(b.mode & MODE_PEERS) || !a.peer_port || !b.peer_port || !free_slot ||
		self.probes[slot] >= self.config.probe_budget || self.probes[partner] >= self.config.probe_budget)
	{
		// A full or unsuitable recipient declines without disturbing existing traffic.
		if (self.profile.on_introduction_declined) self.profile.on_introduction_declined(self.profile.context, self);
		Msg declined = msg(MsgType.INTRODUCTION, 0, b.id, 0, 0, 0, 0);
		self.send(slot, &declined);
		return;
	}
	*free_slot = { .used = true, .pair = (self.run << 32) | ++self.next_pair, .a = slot, .b = partner,
		.expires = now + self.config.probe_timeout };
	self.probes[slot]++;
	self.probes[partner]++;
	ulong expiry = (ulong)(self.config.probe_timeout / MS);
	Msg to_a = msg(MsgType.INTRODUCTION, free_slot.pair, b.id, b.ipv4, b.peer_port, expiry, a.id < b.id ? 1 : 0);
	Msg to_b = msg(MsgType.INTRODUCTION, free_slot.pair, a.id, a.ipv4, a.peer_port, expiry, b.id < a.id ? 1 : 0);
	self.send(slot, &to_a);
	self.send(partner, &to_b);
}

fn void ServerCore.release_introduction(&self, Introduction* i)
{
	if (!i.used) return;
	if (self.probes[i.a] > 0) self.probes[i.a]--;
	if (self.probes[i.b] > 0) self.probes[i.b]--;
	*i = {};
}

fn void ServerCore.probe_done(&self, int slot, ulong pair)
{
	Introduction* i = self.introduction(pair);
	if (i && (i.a == slot || i.b == slot)) self.release_introduction(i);
}

fn void ServerCore.forget_session_introductions(&self, int slot)
{
	foreach (&i : self.introductions) if (i.used && (i.a == slot || i.b == slot)) self.release_introduction(i);
	self.probes[slot] = 0;
	if (self.profile.on_session_forget) self.profile.on_session_forget(self.profile.context, self, slot);
}

fn void ServerCore.advertise_timing(&self, ulong stream)
{
	Msg m = msg(MsgType.SERVER_TIMING, stream, (ulong)self.server_wait, (ulong)self.processing_delay);
	for (int i = 0; i < MAX_SESSIONS; i++) if (self.sessions[i].used) self.send(i, &m);
}

fn void ServerCore.service(&self, long now)
{
	if (self.config.direct_preview)
	{
		self.direct_service(now);
		return;
	}
	for (int i = 0; i < MAX_GRANTS; i++)
	{
		GrantRec* g = &self.grants[i];
		if (g.used && g.lease_until <= now) self.revoke(g, 5);
	}
	foreach (&i : self.introductions)
	{
		if (!i.used || i.expires > now) continue;
		if (self.profile.on_introduction_expired) self.profile.on_introduction_expired(self.profile.context, self);
		self.release_introduction(i);
	}
	if (self.profile.on_service) self.profile.on_service(self.profile.context, self, now);
}
