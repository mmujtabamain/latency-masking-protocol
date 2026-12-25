module lmp;

import std::core::mem;

// Server side of LMP: sessions, the membership index, element stream registration, exact
// verification verdicts, coverage watermarks, grants and optional preview relaying. The server
// consumer verifies each submitted element against what the server actually did; core checks the
// verdict digest, relays the verdict and the consumer's coverage, and never reconciles previews.

const int MAX_SESSIONS       = 256;
const int MAX_STREAMS        = 64;
const int MAX_STREAM_GROUPS  = 32;
const int MAX_GRANTS         = 1024;
const int MAX_INTRODUCTIONS  = 256;
const int MAX_MEASURED_PAIRS = 256;
const int SUBMISSION_RING    = 16;

// The server consumer is told about each accepted submission and answers with verdict() and
// coverage() calls. Submissions stay in a bounded per-(publisher, stream) digest ledger until the
// verdict arrives.
alias SubmitFn = fn void(void* context, int slot, ulong session, ulong stream, ulong sequence, char[] payload);
alias AuthorizeFn = fn bool(void* context, ulong session, ulong group, char role);

struct ServerApp
{
	void* context;
	SubmitFn submit;
	AuthorizeFn authorize;
}

struct Submission
{
	ulong sequence;
	char[DIGEST_SIZE] digest;
	bool pending;
}

struct StreamPublisher
{
	int session; // session slot
	ulong coverage; // highest coverage emitted for this publisher
	ulong last_submitted; // highest validated submitted sequence
	Submission[SUBMISSION_RING] submissions; // indexed by sequence % SUBMISSION_RING
}

struct StreamRec
{
	bool used;
	ulong id;
	int element_size; // fixed element size, 0 = variable up to payload_bound
	int payload_bound;
	ulong[MAX_STREAM_GROUPS] groups;
	int group_count;
	StreamPublisher*[MAX_SESSIONS] publishers;
	int publisher_count;
}

struct SessionRec
{
	bool used;
	ulong id;
	int conn;
	int player;
	uint ipv4;
	ushort port; // observed upstream port
	ushort peer_port; // peer host port the client reports
	char mode;
	long rtt; // client-reported RTT to the server, microseconds
	bool hello; // the client introduced itself and was welcomed
	ulong[MAX_STREAMS] publication_group; // per stream slot: current publication group
	int outgoing_cap; // client caps from HELLO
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
	long verdicts;
	long accepted;
	long rejected;
	long mismatches;
	long duplicates;
	long invalid;
	long relayed;
	long grants;
	long revocations;
	long transfers;
	long introductions;
	long declined;
	long coverage;
}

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
	ulong run; // per-run nonce: session and stream IDs are scoped to one server run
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
	long server_wait; // measured mean wait for simulation and dispatch, advertised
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
}

fn void ServerCore.free(&self)
{
	for (int i = 0; i < self.stream_count; i++)
	{
		StreamRec* s = self.streams[i];
		for (int p = 0; p < s.publisher_count; p++) mem::free(s.publishers[p]);
		mem::free(s);
	}
	self.index.free();
	self.outbox.free();
	mem::free(self.grants);
}

// Registers an element stream. Its elements have a fixed size (or any length up to payload_bound
// when element_size is 0). The permitted groups authorize publication and coverage.
fn bool ServerCore.register_stream(&self, ulong id, ulong[] groups, int payload_bound, int element_size = 0)
{
	if (!id || self.stream_count == MAX_STREAMS || groups.len > MAX_STREAM_GROUPS) return false;
	if (!self.config.direct_preview && !groups.len) return false;
	if (payload_bound <= 0 || payload_bound > MAX_PAYLOAD) return false;
	if (element_size < 0 || element_size > MAX_ELEMENT) return false;
	if (element_size && payload_bound < element_size) return false;
	if (self.stream(id)) return false;
	StreamRec* s = mem::new(StreamRec);
	*s = {
		.used = true,
		.id = id,
		.element_size = element_size,
		.payload_bound = payload_bound,
		.group_count = (int)groups.len
	};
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

fn bool StreamRec.element_ok(&self, char[] payload)
{
	if (!payload.len || payload.len > (usz)self.payload_bound) return false;
	if (self.element_size && payload.len != (usz)self.element_size) return false;
	return true;
}

fn StreamPublisher* ServerCore.stream_publisher(&self, StreamRec* s, int slot, bool create)
{
	for (int i = 0; i < s.publisher_count; i++) if (s.publishers[i].session == slot) return s.publishers[i];
	if (!create || s.publisher_count == MAX_SESSIONS) return null;
	StreamPublisher* p = mem::new(StreamPublisher);
	p.session = slot;
	s.publishers[s.publisher_count++] = p;
	return p;
}

fn void ServerCore.remove_stream_publisher(&self, StreamRec* s, int slot)
{
	for (int i = 0; i < s.publisher_count; i++)
	{
		if (s.publishers[i].session != slot) continue;
		mem::free(s.publishers[i]);
		s.publishers[i] = s.publishers[--s.publisher_count];
		return;
	}
}

// The group in which a session currently publishes a stream, or 0 when it may not publish.
fn ulong ServerCore.publisher_group(&self, int slot, StreamRec* s)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used) return 0;
	int index = self.stream_slot(s.id);
	if (index < 0) return 0;
	ulong group = self.sessions[slot].publication_group[index];
	if (!group || !s.permits(group)) return 0;
	if (!self.index.generation(slot, group, ROLE_PUBLISH)) return 0;
	return group;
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

fn ulong ServerCore.session_id(
	&self,
	int slot
) => slot >= 0 && slot < MAX_SESSIONS && self.sessions[slot].used ? self.sessions[slot].id : 0;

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
	ulong id = self.sessions[slot].id;
	self.announce(slot, false);
	self.revoke_session(slot, 1);
	self.forget_session_introductions(slot);
	self.forget_measurements(slot);
	// Direct interest groups are keyed by the publisher's session: tell its subscribers.
	if (self.config.direct_preview)
	{
		foreach (sub : self.index.subscribers(id))
		{
			if (sub == slot || !self.sessions[sub].used) continue;
			Msg removed = msg(MsgType.SUBSCRIPTION, id, ROLE_SUBSCRIBE, 0, 2);
			self.send(sub, &removed);
		}
	}
	self.index.remove_session(slot);
	for (int i = 0; i < self.stream_count; i++) self.remove_stream_publisher(self.streams[i], slot);
	self.sessions[slot] = { };
	(void)now;
}

// Binds the application's player ID to the session incarnation for every client, so previews
// (keyed by session) and snapshots (keyed by player) refer to the same participant.
fn void ServerCore.announce(&self, int slot, bool present)
{
	SessionRec* s = &self.sessions[slot];
	Msg m         = msg(MsgType.PLAYER, s.id, (ulong)s.player, present ? 1 : 0);
	for (int i = 0; i < MAX_SESSIONS; i++)
	{
		if (!self.sessions[i].used || i == slot) continue;
		if (self.config.direct_preview && !self.sessions[i].hello) continue;
		self.send(i, &m);
		if (present)
		{
			Msg other = msg(MsgType.PLAYER, self.sessions[i].id, (ulong)self.sessions[i].player, 1);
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

// Sends to every subscriber of `group`, and (for verdicts) to the publisher even when it does not
// subscribe to its own publication group. Returns the number of queued records.
fn int ServerCore.send_audience(&self, int publisher, ulong group, Msg* m, bool include_publisher)
{
	int sent;
	bool publisher_told;
	if (group)
	{
		foreach (sub : self.index.subscribers(group))
		{
			if (sub < 0 || sub >= MAX_SESSIONS || !self.sessions[sub].used) continue;
			self.send(sub, m);
			sent++;
			if (sub == publisher) publisher_told = true;
		}
	}
	if (include_publisher && !publisher_told && publisher >= 0 && self.sessions[publisher].used)
	{
		self.send(publisher, m);
		sent++;
	}
	return sent;
}

fn void ServerCore.welcome(&self, int slot)
{
	SessionRec* s = &self.sessions[slot];
	Msg m         = msg(MsgType.WELCOME, s.id, (ulong)s.player, s.ipv4, s.port);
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
	if (self.config.direct_preview && m.type != MsgType.HELLO && !self.sessions[slot].hello)
	{
		self.metrics.invalid++;
		return;
	}
	switch (m.type)
	{
		case MsgType.HELLO:
			if (self.config.direct_preview)
			{
				self.direct_hello(slot, &m, now);
			}
			else
			{
				self.sessions[slot].mode = (char)m.f[0];
				self.sessions[slot].peer_port = (ushort)m.f[1];
				if (self.profile.on_caps) self.profile.on_caps(self.profile.context, self, slot, m.f[2]);
				self.sessions[slot].hello = true;
				self.welcome(slot);
			}
		case MsgType.SUBSCRIBE:
			self.subscribe(slot, m.f[0], (char)m.f[1], now);
		case MsgType.UNSUBSCRIBE:
			self.unsubscribe(slot, m.f[0], (char)m.f[1], now);
		case MsgType.SUBMIT:
			self.submit(slot, &m, now);
		case MsgType.RENEW:
			for (int i = 0; i < m.list_len; i++) self.renew(slot, m.list[i], now);
		case MsgType.RELEASE:
			self.release_grant(slot, m.f[0], now);
		case MsgType.RTT_REPORT:
			self.sessions[slot].rtt = (long)m.f[0];
		case MsgType.PROBE_DONE:
			if (self.config.direct_preview)
			{
				self.direct_probe_done(slot, &m, now);
			}
			else
			{
				self.probe_done(slot, m.f[0]);
			}
		case MsgType.PEER_TIMING:
			int other = self.session_slot(m.f[0]);
			if (other >= 0 && self.index.shared_group(slot, other))
			{
				Msg timing = msg(
					MsgType.PEER_TIMING,
					m.f[0],
					(ulong)(self.sessions[other].rtt > 0 ? self.sessions[other].rtt : 0)
				);
				self.send(slot, &timing);
			}
		case MsgType.REPORT:
			if (self.profile.on_message) self.profile.on_message(self.profile.context, self, slot, &m, now);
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
	if ((role != ROLE_PUBLISH && role != ROLE_SUBSCRIBE) || !group || (self.app.authorize && !self.app.authorize(
		self.app.context,
		session,
		group,
		role
	)))
	{
		Msg denied = msg(MsgType.SUBSCRIPTION, group, role, 0, 1);
		self.send(slot, &denied);
		return;
	}
	bool had         = self.index.generation(slot, group, role) != 0;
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
		if (role == ROLE_PUBLISH) self.sessions[slot].publication_group[i] = group;
	}
	(void)now;
}

fn void ServerCore.send_stream_info(&self, int slot, StreamRec* s)
{
	Msg info = msg(MsgType.STREAM, s.id, (ulong)s.element_size, (ulong)s.payload_bound);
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
	(void)now;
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
	*g = { };
	self.metrics.revocations++;
}

// Element submissions: consecutive per publisher and stream, validated for permission, size,
// sequence and coverage, digested into a bounded ledger and sent to the server consumer.
fn void ServerCore.submit(&self, int slot, Msg* m, long now)
{
	self.metrics.submissions++;
	StreamRec* s   = self.stream(m.f[0]);
	ulong sequence = m.f[1];
	ulong session  = self.sessions[slot].id;
	if (!s || !sequence || !self.sessions[slot].hello || !s.element_ok(m.payload))
	{
		self.metrics.invalid++;
		return;
	}
	ulong group = self.publisher_group(slot, s);
	if (!group)
	{
		self.metrics.invalid++;
		return;
	}
	StreamPublisher* p = self.stream_publisher(s, slot, true);
	if (!p)
	{
		self.metrics.invalid++;
		return;
	}
	if (sequence <= p.coverage || sequence != p.last_submitted + 1)
	{
		self.metrics.invalid++;
		return;
	}
	Submission* sub = &p.submissions[sequence % SUBMISSION_RING];
	if (sub.sequence == sequence && sub.pending) self.metrics.duplicates++;
	sub.sequence = sequence;
	sub.digest = element_digest(m.payload);
	sub.pending = true;
	p.last_submitted = sequence;
	if (self.relay_enabled && !self.paused) self.send_relay(slot, s, sequence, m.payload);
	if (self.app.submit) self.app.submit(self.app.context, slot, session, s.id, sequence, m.payload);
	(void)now;
}

fn void ServerCore.send_relay(&self, int slot, StreamRec* s, ulong sequence, char[] payload)
{
	ulong group = self.publisher_group(slot, s);
	if (!group) return;
	Msg m = msg(MsgType.RELAY, self.sessions[slot].id, s.id, sequence);
	m.payload = payload;
	foreach (sub : self.index.subscribers(group))
	{
		if (sub == slot || sub < 0 || sub >= MAX_SESSIONS || !self.sessions[sub].used) continue;
		if (!(self.sessions[sub].mode & MODE_RELAY)) continue;
		self.send(sub, &m);
		self.metrics.relayed++;
	}
}

// Server-side verdict for a submitted element. An accepted verdict is honored only when its
// 32-byte digest equals the SHA-256 of the submitted element; empty or mismatching digests are
// relayed as rejections. The verdict reaches the publisher and the publisher's subscribers.
fn Status ServerCore.verdict(&self, int slot, ulong stream, ulong sequence, bool accepted, char[] digest)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used
		|| !self.sessions[slot].hello) return Status.NOT_READY;
	StreamRec* s = self.stream(stream);
	if (!s) return Status.INVALID_STREAM;
	if (!sequence) return Status.INVALID;
	StreamPublisher* p = self.stream_publisher(s, slot, false);
	if (!p) return Status.INVALID;
	Submission* sub = &p.submissions[sequence % SUBMISSION_RING];
	if (sub.sequence != sequence || !sub.pending) return Status.INVALID;
	bool ok = accepted && digest.len == DIGEST_SIZE && mem::equals((char*)&sub.digest, digest.ptr, DIGEST_SIZE);
	if (accepted && !ok) self.metrics.mismatches++;
	sub.pending = false;
	char[DIGEST_SIZE] stored = sub.digest;
	Msg v                    = msg(MsgType.VERDICT, s.id, self.sessions[slot].id, sequence, ok ? 1 : 0);
	if (ok) v.payload = stored[..];
	ulong group = self.publisher_group(slot, s);
	self.metrics.verdicts++;
	if (ok)
	{
		self.metrics.accepted++;
	}
	else
	{
		self.metrics.rejected++;
	}
	self.send_audience(slot, group, &v, true);
	return Status.OK;
}

// Coverage for a publisher's stream: monotonic, relayed to the publisher's subscribers.
fn Status ServerCore.coverage(&self, int slot, ulong stream, ulong sequence)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used
		|| !self.sessions[slot].hello) return Status.NOT_READY;
	if (!sequence) return Status.INVALID;
	StreamRec* s = self.stream(stream);
	if (!s) return Status.INVALID_STREAM;
	ulong group = self.publisher_group(slot, s);
	if (!group) return Status.UNAUTHORIZED;
	StreamPublisher* p = self.stream_publisher(s, slot, true);
	if (!p) return Status.INVALID;
	if (sequence <= p.coverage) return Status.INVALID;
	p.coverage = sequence;
	Msg m = msg(MsgType.COVERAGE, s.id, self.sessions[slot].id, sequence);
	self.metrics.coverage += self.send_audience(slot, group, &m, false);
	return Status.OK;
}

// Issues a directed grant for publisher -> subscriber previews in one group. Admission decides
// when; this only checks that both memberships exist and records the lease.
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
		*g = {
			.used = true,
			.id = (self.run << 32) | ++self.next_grant,
			.publisher = publisher,
			.subscriber = subscriber,
			.group = group,
			.publisher_generation = pub_gen,
			.subscriber_generation = sub_gen,
			.lease_until = now + self.config.lease
		};
		Msg m = msg(
			MsgType.GRANT,
			g.id,
			self.sessions[publisher].id,
			self.sessions[subscriber].id,
			group,
			pub_gen,
			sub_gen,
			(ulong)(self.config.lease / MS)
		);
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
	(void)now;
}

// Moves a publisher's publication group for a stream. Active recipients that still subscribe to
// the new group keep their route through a grant transfer; the others lose the grant. Returns
// the new publication generation, or 0.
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
	(void)now;
	return generation;
}

// Explicit server relay of one element to relay-mode subscribers of the publisher's group.
fn Status ServerCore.relay(&self, int slot, ulong stream, ulong sequence, char[] payload)
{
	if (slot < 0 || slot >= MAX_SESSIONS || !self.sessions[slot].used
		|| !self.sessions[slot].hello) return Status.NOT_READY;
	StreamRec* s = self.stream(stream);
	if (!s) return Status.INVALID_STREAM;
	if (!sequence || !s.element_ok(payload))
	{
		self.metrics.invalid++;
		return Status.INVALID;
	}
	if (!self.publisher_group(slot, s))
	{
		self.metrics.invalid++;
		return Status.UNAUTHORIZED;
	}
	StreamPublisher* p = self.stream_publisher(s, slot, false);
	if (p && sequence <= p.coverage)
	{
		self.metrics.invalid++;
		return Status.INVALID;
	}
	if (self.relay_enabled && !self.paused) self.send_relay(slot, s, sequence, payload);
	return Status.OK;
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
	bool relevant = self.index.generation(
		slot,
		group,
		ROLE_PUBLISH
	) && self.index.generation(partner, group, ROLE_SUBSCRIBE);
	foreach (&i : self.introductions)
	{
		if (!i.used || !((i.a == slot && i.b == partner) || (i.a == partner && i.b == slot))) continue;
		long left = i.expires - now;
		Msg again = msg(
			MsgType.INTRODUCTION,
			i.pair,
			b.id,
			b.ipv4,
			b.peer_port,
			(ulong)(left > 0 ? left / MS : 1),
			a.id < b.id ? 1 : 0
		);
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
	if (!relevant || !(a.mode & MODE_PEERS) || !(b.mode & MODE_PEERS) || !a.peer_port || !b.peer_port || !free_slot
		|| self.probes[slot] >= self.config.probe_budget
		|| self.probes[partner] >= self.config.probe_budget)
	{
		if (self.profile.on_introduction_declined) self.profile.on_introduction_declined(self.profile.context, self);
		Msg declined = msg(MsgType.INTRODUCTION, 0, b.id, 0, 0, 0, 0);
		self.send(slot, &declined);
		return;
	}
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
}

fn void ServerCore.release_introduction(&self, Introduction* i)
{
	if (!i.used) return;
	if (self.probes[i.a] > 0) self.probes[i.a]--;
	if (self.probes[i.b] > 0) self.probes[i.b]--;
	*i = { };
}

fn void ServerCore.probe_done(&self, int slot, ulong pair)
{
	Introduction* i = self.introduction(pair);
	if (i && (i.a == slot || i.b == slot)) self.release_introduction(i);
}

fn void ServerCore.forget_measurements(&self, int slot)
{
	for (int i = 0; i < self.measurement_count;)
	{
		if (self.measurements[i].a == slot || self.measurements[i].b == slot)
		{
			self.measurements[i] = self.measurements[--self.measurement_count];
			self.measurements[self.measurement_count] = { };
			continue;
		}
		i++;
	}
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
	if (self.config.direct_preview && self.paused)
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
		if (!i.used || i.expires > now) continue;
		if (self.profile.on_introduction_expired) self.profile.on_introduction_expired(self.profile.context, self);
		self.release_introduction(i);
	}
	for (int i = 0; i < self.measurement_count;)
	{
		if (self.measurements[i].expires <= now)
		{
			self.measurements[i] = self.measurements[--self.measurement_count];
			self.measurements[self.measurement_count] = { };
			continue;
		}
		i++;
	}
	if (self.profile.on_service) self.profile.on_service(self.profile.context, self, now);
}