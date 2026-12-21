module lmp;

import std::core::mem;

// Client side of LMP. Connection handle UPSTREAM is the server; every other handle is a direct
// peer link chosen by the transport adapter. Only the upstream connection can carry authority,
// membership, grants or relayed previews; a peer can only send previews, probes and its hello.

const int MAX_SUBSCRIPTIONS = 2 * MAX_GROUPS_PER_SESSION;
const int MAX_CLIENT_STREAMS = 32;
const int MAX_CLIENT_GRANTS = 128;
const int MAX_PEERS = 32;
const long BASELINE_TIMEOUT = 5 * SEC;

alias InstallFn = fn void(void* context, ulong stream, ulong revision, char[] state);

struct ClientApp
{
	void* context;
	EventFn on_event;
	InstallFn install;
}

struct Subscription
{
	ulong group;
	char role;
	ulong generation;
	bool active;
}

struct Assembly
{
	bool active;
	ulong revision;
	ulong generation;
	int length;
	int received;
	int next_chunk;
	char* buffer;
	long started;
	ulong[MAX_PUBLISHERS] sessions;
	ulong[MAX_PUBLISHERS] through;
	int coverage_count;
}

struct ClientStream
{
	bool used;
	ulong id;
	Policy policy;
	int payload_bound;
	ulong[MAX_LIST] groups;
	int group_count;
	StreamRx* rx;
	CoveredRx* covered;
	ulong next_sequence;      // publisher side: last assigned sequence
	ulong resolved;           // publisher side: last decided own sequence
	Assembly assembly;
	long server_wait;
	long processing_delay;
}

struct ClientGrant
{
	bool used;
	ulong id;
	ulong publisher;
	ulong subscriber;
	ulong group;
	ulong publisher_generation;
	ulong subscriber_generation;
	long lease_until;
}

struct PeerLink
{
	bool used;
	ulong session;
	int conn;
	bool ready;   // Peer hello validated in both directions
}

// Application identities bound to session incarnations by the server (PLAYER records).
struct Binding
{
	ulong session;
	int player;
}

const int MAX_BINDINGS = 256;

struct ClientMetrics
{
	long published;
	long previews_sent;
	long previews_dropped;
	long peer_invalid;
	long upstream_invalid;
	long unauthorized_previews;
	long backpressure;
	long relayed_received;
	long resyncs;
}

struct ClientCore
{
	Config config;
	ulong session;
	int player;
	bool welcomed;
	char mode;
	ushort peer_port;
	uint observed_ipv4;
	Subscription[MAX_SUBSCRIPTIONS] subscriptions;
	ClientStream[MAX_CLIENT_STREAMS] streams;
	ClientGrant[MAX_CLIENT_GRANTS] grants;
	PeerLink[MAX_PEERS] peers;
	Outbox outbox;
	Budget budget;
	ClientApp app;
	ClientMetrics metrics;
	long next_renew;
	long server_rtt;
	Binding[MAX_BINDINGS] bindings;
	Discovery discovery;
}

fn void ClientCore.init(&self, Config config, char mode, ushort peer_port, ClientApp app)
{
	*self = { .config = config, .mode = mode, .peer_port = peer_port, .app = app };
	self.outbox.init(2048);
	self.budget.limit = PREVIEW_BYTES_PER_CLIENT;
	self.discovery.init(config);
}

fn void ClientCore.free(&self)
{
	foreach (&s : self.streams)
	{
		if (!s.used) continue;
		if (s.rx)
		{
			s.rx.free();
			mem::free(s.rx);
		}
		if (s.covered)
		{
			s.covered.free();
			mem::free(s.covered);
		}
		if (s.assembly.buffer) mem::free(s.assembly.buffer);
	}
	self.outbox.free();
	self.discovery.free();
}

// Called once the upstream transport connection is established.
fn void ClientCore.start(&self)
{
	ulong caps = (ulong)(self.config.outgoing_cap & 0xFF) << 16 | (ulong)(self.config.incoming_cap & 0xFF) << 8 |
		(ulong)(self.config.physical_cap & 0xFF);
	Msg hello = msg(MsgType.HELLO, self.mode, self.peer_port, caps);
	self.send(UPSTREAM, &hello);
}

fn bool ClientCore.send(&self, int conn, Msg* m) => self.outbox.push(conn, m);

fn void ClientCore.emit(&self, Event* e)
{
	if (self.app.on_event) self.app.on_event(self.app.context, e);
}

// Receivers report through the core, which reacts to GAP by requesting recovery.
fn void client_sink(void* context, Event* e)
{
	ClientCore* self = (ClientCore*)context;
	if (e.type == EventType.GAP)
	{
		ClientStream* s = self.stream(e.stream);
		if (s) self.request_baseline(s, 1);
	}
	self.emit(e);
}

fn ClientStream* ClientCore.stream(&self, ulong id)
{
	foreach (&s : self.streams) if (s.used && s.id == id) return s;
	return null;
}

fn Subscription* ClientCore.subscription(&self, ulong group, char role)
{
	foreach (&s : self.subscriptions) if (s.active && s.group == group && s.role == role) return s;
	return null;
}

fn bool ClientStream.permits(&self, ulong group)
{
	for (int i = 0; i < self.group_count; i++) if (self.groups[i] == group) return true;
	return false;
}

fn ulong ClientCore.generation(&self, ulong group, char role)
{
	Subscription* s = self.subscription(group, role);
	return s ? s.generation : 0;
}

// Membership requests. Participation stops locally at once on removal; activation waits for the
// server's approval.
fn void ClientCore.subscribe(&self, ulong group, char role)
{
	Msg m = msg(MsgType.SUBSCRIBE, group, role, 0);
	self.send(UPSTREAM, &m);
}

fn void ClientCore.unsubscribe(&self, ulong group, char role)
{
	self.drop_membership(group, role);
	Msg m = msg(MsgType.UNSUBSCRIBE, group, role);
	self.send(UPSTREAM, &m);
}

fn void ClientCore.drop_membership(&self, ulong group, char role)
{
	Subscription* sub = self.subscription(group, role);
	if (sub) *sub = {};
	foreach (&g : self.grants)
	{
		if (!g.used || g.group != group) continue;
		if ((role == ROLE_SUBSCRIBE && g.subscriber == self.session) || (role == ROLE_PUBLISH && g.publisher == self.session))
		{
			self.forget_grant(g);
		}
	}
	if (role != ROLE_SUBSCRIBE) return;
	foreach (&s : self.streams)
	{
		if (!s.used || !s.permits(group)) continue;
		if (s.rx)
		{
			// Stop accepting the stream's previews and discard their overlays; a rejoin needs a new baseline.
			for (int p = 0; p < s.rx.publisher_count; p++) s.rx.discard_publisher(s.rx.publishers[p].session);
			s.rx.ready = false;
		}
	}
}

// Publishes an operation on an ordered stream: the upstream submission is queued before any
// preview copy; previews are optional and their failure only increments a metric.
fn Status ClientCore.publish(&self, ulong stream, char[] payload, OpId* id)
{
	ClientStream* s = self.stream(stream);
	if (!s || !s.policy.decided()) return Status.INVALID_STREAM;
	if (!self.welcomed) return Status.NOT_READY;
	ulong group = s.groups[0];
	if (!self.generation(group, ROLE_PUBLISH)) return Status.UNAUTHORIZED;
	if (payload.len > s.payload_bound) return Status.TOO_LARGE;
	if (self.outbox.space() < 1)
	{
		self.metrics.backpressure++;
		return Status.BACKPRESSURE;
	}
	OpId op = { self.session, stream, s.next_sequence + 1 };
	Msg submit = msg(MsgType.SUBMIT, op.session, op.stream, op.sequence);
	submit.payload = payload;
	if (!self.send(UPSTREAM, &submit)) return Status.BACKPRESSURE;
	s.next_sequence++;
	self.metrics.published++;
	*id = op;
	if (s.policy == Policy.AUTHORITATIVE) return Status.OK;
	Msg preview = msg(MsgType.PREVIEW, 0, op.session, op.stream, op.sequence);
	preview.payload = payload;
	foreach (&g : self.grants)
	{
		if (!g.used || g.publisher != self.session || !s.permits(g.group)) continue;
		int conn = self.peer_conn(g.subscriber);
		if (conn < 0) continue;
		preview.f[0] = g.id;
		if (self.outbox.space() < 1 || !self.send(conn, &preview))
		{
			self.metrics.previews_dropped++;
			continue;
		}
		self.metrics.previews_sent++;
	}
	return Status.OK;
}

// Sends a COVERED batch (fixed-size elements for sequences newest - n + 1 .. newest) to every
// outgoing route of the publisher's current group. The application has already queued the same
// operations upstream on its own channel. Returns the number of previews sent.
fn int ClientCore.preview_covered(&self, ulong stream, ulong group, ulong newest, int element, char[] payload)
{
	ClientStream* s = self.stream(stream);
	if (!s || s.policy != Policy.COVERED || !self.generation(group, ROLE_PUBLISH)) return 0;
	Msg preview = msg(MsgType.PREVIEW, 0, self.session, stream, newest);
	preview.flags = (char)(0x80 | element);
	preview.payload = payload;
	int sent;
	foreach (&g : self.grants)
	{
		if (!g.used || g.publisher != self.session || g.group != group) continue;
		int conn = self.peer_conn(g.subscriber);
		if (conn < 0) continue;
		preview.f[0] = g.id;
		if (self.outbox.space() < 1 || !self.send(conn, &preview))
		{
			self.metrics.previews_dropped++;
			continue;
		}
		sent++;
		self.metrics.previews_sent++;
	}
	return sent;
}

// Checkpoint coverage for a COVERED stream comes from the application's own authoritative feed.
fn void ClientCore.covered_checkpoint(&self, ulong stream, ulong publisher, ulong coverage, long now)
{
	ClientStream* s = self.stream(stream);
	if (s && s.covered) s.covered.on_checkpoint(publisher, coverage, now);
}

fn int ClientCore.peer_conn(&self, ulong session)
{
	foreach (&p : self.peers) if (p.used && p.ready && p.session == session) return p.conn;
	return -1;
}

fn ulong ClientCore.peer_session(&self, int conn)
{
	foreach (&p : self.peers) if (p.used && p.conn == conn) return p.session;
	return 0;
}

// Binds a validated peer link to a session (after Peer hello, or directly in tests).
fn bool ClientCore.bind_peer(&self, ulong session, int conn)
{
	foreach (&p : self.peers)
	{
		if (p.used && (p.session == session || p.conn == conn))
		{
			*p = { .used = true, .session = session, .conn = conn, .ready = true };
			return true;
		}
	}
	foreach (&p : self.peers)
	{
		if (p.used) continue;
		*p = { .used = true, .session = session, .conn = conn, .ready = true };
		return true;
	}
	return false;
}

// A peer connection went away: stop its routes and discard its provisional overlays.
fn void ClientCore.peer_lost(&self, int conn)
{
	foreach (&p : self.peers)
	{
		if (!p.used || p.conn != conn) continue;
		ulong session = p.session;
		*p = {};
		self.discard_publisher(session);
		self.discovery.on_peer_lost(self, session);
	}
}

fn void ClientCore.discard_publisher(&self, ulong session)
{
	foreach (&s : self.streams)
	{
		if (!s.used) continue;
		if (s.rx) s.rx.discard_publisher(session);
		if (s.covered) s.covered.discard(session);
	}
}

fn ClientGrant* ClientCore.grant(&self, ulong id)
{
	if (!id) return null;
	foreach (&g : self.grants) if (g.used && g.id == id) return g;
	return null;
}

fn void ClientCore.forget_grant(&self, ClientGrant* g, long now = 0)
{
	ulong publisher = g.publisher;
	ulong subscriber = g.subscriber;
	bool incoming = g.subscriber == self.session;
	*g = {};
	if (incoming)
	{
		self.discard_publisher(publisher);
	}
	else
	{
		self.discovery.on_grant_gone(self, subscriber, now);
	}
}

// Number of active directed grants in a direction.
fn int ClientCore.direction_count(&self, bool outgoing)
{
	int n;
	foreach (&g : self.grants)
	{
		if (!g.used) continue;
		if (outgoing ? g.publisher == self.session : g.subscriber == self.session) n++;
	}
	return n;
}

fn void ClientCore.on_receive(&self, int conn, int channel, char[] bytes, long now)
{
	Msg m;
	if (!decode(bytes, channel, &m))
	{
		if (conn == UPSTREAM)
		{
			self.metrics.upstream_invalid++;
		}
		else
		{
			self.metrics.peer_invalid++;
		}
		return;
	}
	if (conn != UPSTREAM)
	{
		self.on_peer_message(conn, &m, now);
		return;
	}
	switch (m.type)
	{
		case MsgType.WELCOME:
			self.session = m.f[0];
			self.player = (int)m.f[1];
			self.observed_ipv4 = (uint)m.f[2];
			self.welcomed = true;
		case MsgType.SUBSCRIPTION:
			self.on_subscription(&m);
		case MsgType.STREAM:
			self.on_stream(&m, now);
		case MsgType.BASELINE_BEGIN:
		case MsgType.BASELINE_CHUNK:
		case MsgType.BASELINE_END:
		case MsgType.COVERAGE:
			self.on_baseline(&m, now);
		case MsgType.CANONICAL:
			self.on_canonical(&m, now);
		case MsgType.REJECT:
			self.on_reject(&m, now);
		case MsgType.RESYNC:
			ClientStream* s = self.stream(m.f[0]);
			if (s)
			{
				self.metrics.resyncs++;
				s.next_sequence = m.f[1];
				s.resolved = m.f[1];
			}
		case MsgType.GRANT:
			self.on_grant(&m, now);
		case MsgType.GRANT_TRANSFER:
			ClientGrant* g = self.grant(m.f[0]);
			if (g)
			{
				g.id = m.f[1];
				g.group = m.f[2];
				g.publisher_generation = m.f[3];
				if (g.subscriber == self.session) g.subscriber_generation = self.generation(g.group, ROLE_SUBSCRIBE);
			}
		case MsgType.REVOKE:
			ClientGrant* g = self.grant(m.f[0]);
			if (g) self.forget_grant(g, now);
		case MsgType.SERVER_TIMING:
			ClientStream* s = self.stream(m.f[0]);
			if (s)
			{
				s.server_wait = (long)m.f[1];
				s.processing_delay = (long)m.f[2];
			}
		case MsgType.RELAY:
			self.on_relay(&m, now);
		case MsgType.PLAYER:
			self.bind_player(m.f[0], (int)m.f[1], m.f[2] != 0);
		default:
			self.discovery.on_upstream(self, &m, now);
	}
}

fn void ClientCore.bind_player(&self, ulong session, int player, bool present)
{
	foreach (&b : self.bindings)
	{
		if (b.session == session || (present && b.player == player))
		{
			if (present)
			{
				*b = { session, player };
			}
			else
			{
				*b = {};
				self.discard_publisher(session);
				self.discovery.forget(self, session);
			}
			return;
		}
	}
	if (!present) return;
	foreach (&b : self.bindings)
	{
		if (b.session) continue;
		*b = { session, player };
		return;
	}
}

fn ulong ClientCore.session_of(&self, int player)
{
	if (player == self.player) return self.session;
	foreach (&b : self.bindings) if (b.session && b.player == player) return b.session;
	return 0;
}

fn int ClientCore.player_of(&self, ulong session)
{
	if (session == self.session) return self.player;
	foreach (&b : self.bindings) if (b.session == session) return b.player;
	return 0;
}

fn void ClientCore.on_subscription(&self, Msg* m)
{
	ulong group = m.f[0];
	char role = (char)m.f[1];
	ulong generation = m.f[2];
	if (m.f[3] != 0)
	{
		self.drop_membership(group, role);
		return;
	}
	Subscription* sub = self.subscription(group, role);
	if (!sub)
	{
		foreach (&s : self.subscriptions)
		{
			if (s.active) continue;
			sub = s;
			break;
		}
		if (!sub) return;
	}
	*sub = { .group = group, .role = role, .generation = generation, .active = true };
	if (role == ROLE_PUBLISH)
	{
		// A publisher moved to a new publication group drops its old one.
		foreach (&s : self.subscriptions)
		{
			if (!s.active || s.role != ROLE_PUBLISH || s.group == group) continue;
			ClientStream* covered = null;
			foreach (&st : self.streams) if (st.used && st.policy == Policy.COVERED && st.permits(group) && st.permits(s.group)) covered = st;
			if (covered) *s = {};
		}
	}
	self.discovery.on_membership(self);
}

fn void ClientCore.on_stream(&self, Msg* m, long now)
{
	ulong id = m.f[0];
	ClientStream* s = self.stream(id);
	if (!s)
	{
		foreach (&slot : self.streams)
		{
			if (slot.used) continue;
			s = slot;
			break;
		}
		if (!s || m.f[1] > Policy.COVERED.ordinal) return;
		*s = { .used = true, .id = id, .policy = (Policy)m.f[1], .payload_bound = (int)m.f[2] };
		Sink sink = { &client_sink, self };
		if (s.policy == Policy.COVERED)
		{
			s.covered = mem::new(CoveredRx);
			s.covered.init(id, self.config.expiry_initial, sink);
		}
		else
		{
			s.rx = mem::new(StreamRx);
			s.rx.init(id, s.policy, self.config.expiry_initial, &self.budget, sink);
		}
	}
	s.group_count = m.list_len;
	for (int i = 0; i < m.list_len; i++) s.groups[i] = m.list[i];
}

fn void ClientCore.request_baseline(&self, ClientStream* s, int reason)
{
	if (s.assembly.active) return;
	Msg m = msg(MsgType.RECOVERY, s.id, self.generation(s.groups[0], ROLE_SUBSCRIBE), s.rx ? s.rx.revision : 0, (ulong)reason);
	self.send(UPSTREAM, &m);
}

fn void ClientCore.on_baseline(&self, Msg* m, long now)
{
	ClientStream* s = self.stream(m.f[0]);
	if (!s || !s.rx) return;
	Assembly* a = &s.assembly;
	switch (m.type)
	{
		case MsgType.BASELINE_BEGIN:
			if (m.f[3] > BASELINE_LIMIT) return;
			if (!a.buffer) a.buffer = mem::malloc(BASELINE_LIMIT);
			*a = { .active = true, .revision = m.f[1], .generation = m.f[2], .length = (int)m.f[3], .buffer = a.buffer,
				.started = now };
			s.rx.recovering = true;
		case MsgType.BASELINE_CHUNK:
			if (!a.active || m.f[1] != (ulong)a.next_chunk || a.received + (int)m.payload.len > a.length)
			{
				self.abort_assembly(s);
				return;
			}
			mem::copy(a.buffer + a.received, m.payload.ptr, m.payload.len);
			a.received += (int)m.payload.len;
			a.next_chunk++;
		case MsgType.COVERAGE:
			if (a.active)
			{
				if (a.coverage_count < MAX_PUBLISHERS)
				{
					a.sessions[a.coverage_count] = m.f[1];
					a.through[a.coverage_count++] = m.f[2];
				}
			}
			else
			{
				s.rx.on_coverage(m.f[1], m.f[2]);
			}
		case MsgType.BASELINE_END:
			if (!a.active || a.received != a.length || m.f[1] != a.revision)
			{
				self.abort_assembly(s);
				return;
			}
			a.active = false;
			// Never expose partially assembled state: install only the complete baseline.
			if (self.app.install) self.app.install(self.app.context, s.id, a.revision, a.buffer[:a.length]);
			s.rx.install_baseline(a.revision, a.sessions[:a.coverage_count], a.through[:a.coverage_count], now);
		default:
	}
}

fn void ClientCore.abort_assembly(&self, ClientStream* s)
{
	s.assembly.active = false;
	self.request_baseline(s, 2);
}

fn bool ClientCore.subscribed_to(&self, ClientStream* s)
{
	for (int i = 0; i < s.group_count; i++) if (self.generation(s.groups[i], ROLE_SUBSCRIBE)) return true;
	return false;
}

fn void ClientCore.on_canonical(&self, Msg* m, long now)
{
	OpId id = { m.f[2], m.f[3], m.f[4] };
	ClientStream* s = self.stream(id.stream);
	if (!s || !s.rx || m.f[1] > Outcome.REJECTED.ordinal) return;
	Outcome outcome = (Outcome)m.f[1];
	if (id.session == self.session && id.sequence > s.resolved) s.resolved = id.sequence;
	if (!self.subscribed_to(s))
	{
		// A publisher that does not subscribe still hears its own decision exactly once.
		Event e = { .type = EventType.DELIVER, .stream = s.id, .id = id, .revision = m.f[0], .outcome = outcome, .payload = m.payload };
		self.emit(&e);
		return;
	}
	s.rx.on_canonical(m.f[0], outcome, id, m.payload, now);
}

fn void ClientCore.on_reject(&self, Msg* m, long now)
{
	OpId id = { m.f[0], m.f[1], m.f[2] };
	ClientStream* s = self.stream(id.stream);
	if (!s || !s.rx) return;
	if (id.session == self.session && id.sequence > s.resolved) s.resolved = id.sequence;
	if (!self.subscribed_to(s))
	{
		Event e = { .type = EventType.REJECT, .stream = s.id, .id = id, .outcome = Outcome.REJECTED };
		self.emit(&e);
		return;
	}
	s.rx.on_reject(id, now);
}

fn void ClientCore.on_grant(&self, Msg* m, long now)
{
	ulong publisher = m.f[1];
	ulong subscriber = m.f[2];
	if (publisher != self.session && subscriber != self.session) return;
	ClientGrant* g = self.grant(m.f[0]);
	if (!g)
	{
		foreach (&slot : self.grants)
		{
			if (slot.used) continue;
			g = slot;
			break;
		}
		if (!g) return;
	}
	*g = { .used = true, .id = m.f[0], .publisher = publisher, .subscriber = subscriber, .group = m.f[3],
		.publisher_generation = m.f[4], .subscriber_generation = m.f[5], .lease_until = now + (long)m.f[6] * MS };
	self.discovery.on_grant(self, g, now);
}

// A preview is accepted only on the route its grant was issued for, from the grant's publisher,
// for a group the stream permits, while the receiver's subscription generation still matches.
fn ClientGrant* ClientCore.authorize_preview(&self, int conn, ulong grant, ulong publisher, ClientStream* s)
{
	ClientGrant* g = self.grant(grant);
	if (!g || g.subscriber != self.session || g.publisher != publisher) return null;
	if (self.peer_conn(publisher) != conn || !s.permits(g.group)) return null;
	if (self.generation(g.group, ROLE_SUBSCRIBE) != g.subscriber_generation) return null;
	return g;
}

fn void ClientCore.on_peer_message(&self, int conn, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.PREVIEW:
			OpId id = { m.f[1], m.f[2], m.f[3] };
			ClientStream* s = self.stream(id.stream);
			if (!s || !self.authorize_preview(conn, m.f[0], id.session, s))
			{
				self.metrics.unauthorized_previews++;
				return;
			}
			self.discovery.on_preview_arrival(self, conn, id, now);
			if (s.covered)
			{
				if (!(m.flags & 0x80)) return;
				(void)s.covered.on_batch(id.session, id.sequence, m.flags & 0x7F, m.payload, now);
			}
			else if (s.rx)
			{
				(void)s.rx.on_preview(id, m.payload, m.f[0], now);
			}
		case MsgType.PEER_HELLO:
		case MsgType.PROBE:
		case MsgType.PROBE_REPLY:
			self.discovery.on_peer(self, conn, m, now);
		default:
			// Authority, membership or grants from a peer are never accepted.
			self.metrics.peer_invalid++;
	}
}

fn void ClientCore.on_relay(&self, Msg* m, long now)
{
	ClientStream* s = self.stream(m.f[1]);
	if (!s || !s.covered || !(m.flags & 0x80) || !self.subscribed_to(s)) return;
	self.metrics.relayed_received++;
	(void)s.covered.on_batch(m.f[0], m.f[2], m.flags & 0x7F, m.payload, now);
}

fn void ClientCore.service(&self, long now)
{
	foreach (&s : self.streams)
	{
		if (!s.used) continue;
		if (s.rx) s.rx.service(now);
		if (s.covered) s.covered.service(now);
		if (s.assembly.active && now - s.assembly.started > BASELINE_TIMEOUT) self.abort_assembly(s);
	}
	// Leases are renewed in one batch per connection.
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
	self.discovery.service(self, now);
}
