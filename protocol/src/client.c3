module lmp;

import std::core::mem;

// Client side of LMP. Connection handle UPSTREAM is the server; every other handle is a direct
// peer link chosen by the transport adapter. Only the upstream connection can carry authority,
// membership, verdicts, coverage or relayed previews; a peer can only send previews, probes and
// its hello.

const int MAX_SUBSCRIPTIONS  = 2 * MAX_GROUPS_PER_SESSION;
const int MAX_CLIENT_STREAMS = 32;
const int MAX_CLIENT_GRANTS  = 128;
const int MAX_PEERS          = 32;
const int MAX_BINDINGS       = 256;
const int REVOKED_MEMORY     = 16;
const long REVOKED_WINDOW    = 2 * SEC;

struct ClientApp
{
	void* context;
	EventFn on_event;
}

struct Subscription
{
	ulong group;
	char role;
	ulong generation;
	bool active;
}

struct ClientStream
{
	bool used;
	ulong id;
	int element_size; // fixed element size, 0 = variable up to payload_bound
	int payload_bound;
	ulong[MAX_LIST] groups;
	int group_count;
	ElementRx* rx;
	ulong next_sequence; // publisher side: last assigned sequence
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
	long last_preview; // receiver: last accepted preview on this route
	long off_since; // receiver: a transfer is pending since this preview time
}

struct PeerLink
{
	bool used;
	ulong session;
	int conn;
	bool ready; // Peer hello validated in both directions
}

// Application identities bound to session incarnations by the server (PLAYER records).
struct Binding
{
	ulong session;
	int player;
}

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
	long stale_previews;
	long transfers;
	long transfer_off_sum;
	long transfer_off_count;
	long transfer_off_max;
	long probe_successes;
	long probe_failures;
	long hellos_rejected;
	long refused_connections;
	long coverage_received;
	long verdicts_accepted;
	long verdicts_rejected;
}

struct Revoked
{
	ulong grant;
	long at;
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
	ClientApp app;
	ClientMetrics metrics;
	long next_renew;
	long server_rtt; // own RTT to the server, microseconds; -1 unknown
	long upstream_queue; // measured sampling-to-send time, including any sending delay
	long next_rtt_report;
	Revoked[REVOKED_MEMORY] revoked;
	int revoked_next;
	Binding[MAX_BINDINGS] bindings;
	Link[MAX_LINKS] links;
	IntroRec[16] intros;
	Dial[8] dials;
	int dial_count;
	Dial current_dial;
	int[16] hangups;
	int hangup_count;
	ulong next_nonce;
	ClientProfile profile;
	bool links_enabled;
}

fn void ClientCore.init(&self, Config config, char mode, ushort peer_port, ClientApp app)
{
	*self = {
		.config = config,
		.mode = mode,
		.peer_port = peer_port,
		.app = app,
		.server_rtt = -1,
		.links_enabled = (mode & MODE_PEERS) != 0 && (!config.direct_preview || peer_port != 0)
	};
	self.outbox.init(2048);
}

fn void ClientCore.free(&self)
{
	foreach (&s : self.streams)
	{
		if (!s.used || !s.rx) continue;
		s.rx.free();
		mem::free(s.rx);
	}
	self.outbox.free();
}

// Called once the upstream transport connection is established.
fn void ClientCore.start(&self)
{
	if (self.config.direct_preview)
	{
		self.send_direct_hello();
		return;
	}
	ulong caps = (ulong)(self.config.outgoing_cap & 0xFF) << 16 | (ulong)(self.config.incoming_cap & 0xFF) << 8
		| (ulong)(self.config.physical_cap & 0xFF);
	Msg hello  = msg(MsgType.HELLO, self.mode, self.peer_port, caps);
	self.send(UPSTREAM, &hello);
}

fn bool ClientCore.send(&self, int conn, Msg* m) => self.outbox.push(conn, m);

fn void ClientCore.emit(&self, Event* e)
{
	if (self.app.on_event) self.app.on_event(self.app.context, e);
}

fn void client_sink(void* context, Event* e)
{
	ClientCore* self = (ClientCore*)context;
	self.emit(e);
}

fn void ClientCore.remember_revoked(&self, ulong grant, long now)
{
	self.revoked[self.revoked_next] = { grant, now };
	self.revoked_next = (self.revoked_next + 1) % REVOKED_MEMORY;
}

fn bool ClientCore.recently_revoked(&self, ulong grant, long now)
{
	foreach (r : self.revoked) if (r.grant == grant && now - r.at <= REVOKED_WINDOW) return true;
	return false;
}

// The adapter reports its measured RTT to the server; the server learns it at most once per
// reevaluation period and shares it only with publishers that receive this client as a candidate.
fn void ClientCore.set_server_rtt(&self, long rtt, long now)
{
	if (rtt < 0) return;
	self.server_rtt = rtt;
	if (self.config.direct_preview) return;
	if (!self.welcomed || now < self.next_rtt_report) return;
	self.next_rtt_report = now + self.config.reevaluate_interval;
	Msg report = msg(MsgType.RTT_REPORT, (ulong)rtt);
	self.send(UPSTREAM, &report);
}

// The server's advertised wait for a group's streams (the largest of them), or -1 when unknown.
fn long ClientCore.server_wait_for(&self, ulong group)
{
	long wait = -1;
	foreach (&s : self.streams)
	{
		if (s.used && s.permits(group) && s.server_wait > wait) wait = s.server_wait;
	}
	return wait;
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

fn bool ClientCore.has_subscription(&self, char role)
{
	foreach (&s : self.subscriptions) if (s.active && s.role == role) return true;
	return false;
}

fn bool ClientStream.permits(&self, ulong group)
{
	if (self.group_count == 0) return true;
	for (int i = 0; i < self.group_count; i++) if (self.groups[i] == group) return true;
	return false;
}

fn bool ClientCore.subscribed_to(&self, ClientStream* s)
{
	if (!s.group_count) return self.has_subscription(ROLE_SUBSCRIBE);
	for (int i = 0; i < s.group_count; i++) if (self.generation(s.groups[i], ROLE_SUBSCRIBE)) return true;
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

// The group this client currently publishes the stream in, or 0. The server records the most
// recently subscribed permitted publication group for the stream, so the client uses the same.
fn ulong ClientCore.publication_group(&self, ulong stream)
{
	ClientStream* st = self.stream(stream);
	ulong group;
	foreach (&s : self.subscriptions)
	{
		if (!s.active || s.role != ROLE_PUBLISH) continue;
		if (!st || st.permits(s.group)) group = s.group;
	}
	return group;
}

fn void ClientCore.drop_membership(&self, ulong group, char role)
{
	Subscription* sub = self.subscription(group, role);
	if (sub) *sub = { };
	foreach (&g : self.grants)
	{
		if (!g.used || g.group != group) continue;
		if ((role == ROLE_SUBSCRIBE && g.subscriber == self.session)
			|| (role == ROLE_PUBLISH && g.publisher == self.session))
		{
			self.forget_grant(g, 0, 2);
		}
	}
	if (role != ROLE_SUBSCRIBE) return;
	foreach (&s : self.streams)
	{
		if (!s.used || !s.rx || !s.permits(group)) continue;
		if (s.group_count == 0)
		{
			// Direct-previews groups are keyed by the publisher's session.
			s.rx.discard(group);
		}
		else
		{
			for (int p = 0; p < s.rx.publisher_count; p++) s.rx.discard(s.rx.publishers[p].session);
		}
	}
}

// Publishes one element on an element stream: the upstream SUBMIT is queued before any preview
// copy. The returned sequence starts at 1 per publisher and stream.
fn Status ClientCore.publish(&self, ulong stream, char[] element, long now, ulong* out_sequence)
{
	if (out_sequence) *out_sequence = 0;
	ClientStream* s = self.stream(stream);
	if (!s || !s.rx) return Status.INVALID_STREAM;
	if (!self.welcomed) return Status.NOT_READY;
	ulong group = self.publication_group(stream);
	if (!group || !self.generation(group, ROLE_PUBLISH)) return Status.UNAUTHORIZED;
	if (element.len > (usz)s.payload_bound) return Status.TOO_LARGE;
	if (!s.rx.valid_payload(element)) return Status.INVALID;
	if (self.outbox.space() < 1)
	{
		self.metrics.backpressure++;
		return Status.BACKPRESSURE;
	}
	ulong sequence = s.next_sequence + 1;
	Msg submit     = msg(MsgType.SUBMIT, stream, sequence);
	submit.payload = element;
	if (!self.send(UPSTREAM, &submit))
	{
		self.metrics.backpressure++;
		return Status.BACKPRESSURE;
	}
	s.next_sequence = sequence;
	self.metrics.published++;
	if (out_sequence) *out_sequence = sequence;
	Msg preview = msg(MsgType.PREVIEW, 0, self.session, stream, sequence);
	preview.payload = element;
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
		self.metrics.previews_sent++;
		Link* l = self.link_by_conn(conn);
		if (l) l.last_used = now;
	}
	return Status.OK;
}

// Sends one element preview over outgoing routes of a group without submitting it upstream.
// Returns the number of previews sent.
fn int ClientCore.preview_element(&self, ulong stream, ulong group, ulong sequence, char[] element, long now)
{
	if (!sequence) return 0;
	ClientStream* s = self.stream(stream);
	if (!s || !s.rx || !group || !s.permits(group) || !self.generation(group, ROLE_PUBLISH)) return 0;
	if (!s.rx.valid_payload(element)) return 0;
	Msg preview = msg(MsgType.PREVIEW, 0, self.session, stream, sequence);
	preview.payload = element;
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
		Link* l = self.link_by_conn(conn);
		if (l) l.last_used = now;
	}
	return sent;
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

// A peer link closed. `graceful`: the other side closed it on purpose (an unneeded standby or
// probe link), which is not a path failure.
fn void ClientCore.peer_lost(&self, int conn, bool graceful = false)
{
	foreach (&p : self.peers)
	{
		if (!p.used || p.conn != conn) continue;
		ulong session = p.session;
		*p = { };
		bool had_link;
		foreach (&l : self.links)
		{
			if (!l.used || l.session != session) continue;
			had_link = true;
			*l = { };
		}
		self.discard_publisher(session);
		if (self.profile.on_peer_lost) self.profile.on_peer_lost(
			self.profile.context,
			self,
			session,
			graceful,
			had_link
		);
		// Grants over the lost link are released so both budgets free up.
		foreach (&g : self.grants)
		{
			if (!g.used || (g.publisher != session && g.subscriber != session)) continue;
			Msg release = msg(MsgType.RELEASE, g.id, 7);
			(void)self.send(UPSTREAM, &release);
		}
	}
}

fn void ClientCore.discard_publisher(&self, ulong session)
{
	foreach (&s : self.streams)
	{
		if (!s.used || !s.rx) continue;
		s.rx.discard(session);
	}
}

fn void ClientCore.forget_publisher(&self, ulong session)
{
	foreach (&s : self.streams)
	{
		if (!s.used || !s.rx) continue;
		s.rx.forget(session);
	}
}

fn ClientGrant* ClientCore.grant(&self, ulong id)
{
	if (!id) return null;
	foreach (&g : self.grants) if (g.used && g.id == id) return g;
	return null;
}

fn void ClientCore.emit_revoke(&self, ClientGrant* g, int reason, long now)
{
	Event e = {
		.type = EventType.REVOKE,
		.stream = 0,
		.id = { g.publisher, 0, 0 },
		.subscriber = g.subscriber,
		.grant = g.id,
		.group = g.group,
		.reason = reason
	};
	self.emit(&e);
	(void)now;
}

fn void ClientCore.forget_grant(&self, ClientGrant* g, long now = 0, int reason = 0)
{
	ulong publisher  = g.publisher;
	ulong subscriber = g.subscriber;
	bool incoming    = g.subscriber == self.session;
	self.emit_revoke(g, reason, now);
	*g = { };
	if (incoming)
	{
		self.discard_publisher(publisher);
	}
	else if (self.profile.on_grant_gone)
	{
		self.profile.on_grant_gone(self.profile.context, self, subscriber, now);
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
		case MsgType.COVERAGE:
			self.on_coverage(&m, now);
		case MsgType.VERDICT:
			self.on_verdict(&m);
		case MsgType.GRANT:
			self.on_grant(&m, now);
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
				Event e = {
					.type = EventType.GRANT,
					.stream = 0,
					.id = { g.publisher, 0, 0 },
					.subscriber = g.subscriber,
					.grant = g.id,
					.group = g.group,
					.transfer = true
				};
				self.emit(&e);
			}
		case MsgType.REVOKE:
			ClientGrant* g = self.grant(m.f[0]);
			if (g)
			{
				self.remember_revoked(g.id, now);
				self.forget_grant(g, now, (int)m.f[1]);
			}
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
			self.bind_player(m.f[0], (int)m.f[1], m.f[2], now);
		case MsgType.PEER_TIMING:
			if (self.profile.on_peer_timing)
			{
				self.profile.on_peer_timing(self.profile.context, self, m.f[0], m.f[1], now);
			}
			else
			{
				self.metrics.upstream_invalid++;
			}
		case MsgType.INTRODUCTION:
			self.on_introduction(&m, now);
		default:
			if (self.profile.on_message)
			{
				self.profile.on_message(self.profile.context, self, &m, now);
			}
			else
			{
				self.metrics.upstream_invalid++;
			}
	}
}

fn void ClientCore.bind_player(&self, ulong session, int player, ulong present_bits, long now = 0)
{
	bool present = present_bits != 0;
	if (self.config.direct_preview && !present)
	{
		self.forget_publisher(session);
		foreach (&g : self.grants)
		{
			if (!g.used || (g.publisher != session && g.subscriber != session)) continue;
			self.emit_revoke(g, 1, now);
			*g = { };
		}
		foreach (&l : self.links) if (l.used && l.session == session) self.hangup(l);
		foreach (&b : self.bindings) if (b.session == session) *b = { };
		return;
	}
	foreach (&b : self.bindings)
	{
		if (b.session == session || (present && b.player == player))
		{
			if (present)
			{
				*b = { .session = session, .player = player };
			}
			else
			{
				*b = { };
				self.discard_publisher(session);
				if (self.profile.on_session_forgotten) self.profile.on_session_forgotten(
					self.profile.context,
					self,
					session
				);
				foreach (&l : self.links) if (l.used && l.session == session) self.hangup(l);
			}
			return;
		}
	}
	if (!present) return;
	foreach (&b : self.bindings)
	{
		if (b.session) continue;
		*b = { .session = session, .player = player };
		return;
	}
	(void)now;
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
	ulong group      = m.f[0];
	char role        = (char)m.f[1];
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
		// A publisher moved to a new publication group drops its old one when a stream spans both.
		foreach (&s : self.subscriptions)
		{
			if (!s.active || s.role != ROLE_PUBLISH || s.group == group) continue;
			ClientStream* shared = null;
			foreach (&st : self.streams) if (st.used && st.permits(group) && st.permits(s.group)) shared = st;
			if (shared)
			{
				if (self.profile.on_publication_moved)
				{
					self.profile.on_publication_moved(self.profile.context, self, s.group, group);
				}
				*s = { };
			}
		}
	}
	if (self.profile.on_membership) self.profile.on_membership(self.profile.context, self);
}

fn void ClientCore.on_stream(&self, Msg* m, long now)
{
	ulong id    = m.f[0];
	int element = (int)m.f[1];
	int bound   = (int)m.f[2];
	if (!id || bound <= 0 || bound > lmp::MAX_PAYLOAD || element < 0 || element > lmp::MAX_ELEMENT
		|| (element && element > bound)) return;
	ClientStream* s = self.stream(id);
	if (!s)
	{
		foreach (&slot : self.streams)
		{
			if (slot.used) continue;
			s = slot;
			break;
		}
		if (!s) return;
		*s = { .used = true, .id = id, .element_size = element, .payload_bound = bound };
		s.rx = mem::new(ElementRx);
		s.rx.init(id, element, bound, { &client_sink, self });
	}
	else
	{
		s.element_size = element;
		s.payload_bound = bound;
		if (s.rx)
		{
			s.rx.element = element;
			s.rx.payload_bound = bound;
		}
	}
	s.group_count = m.list_len;
	for (int i = 0; i < m.list_len; i++) s.groups[i] = m.list[i];
	(void)now;
}

fn void ClientCore.on_coverage(&self, Msg* m, long now)
{
	ClientStream* s = self.stream(m.f[0]);
	if (!s || !s.rx || !m.f[1] || !m.f[2]) return;
	if (s.rx.on_coverage(m.f[1], m.f[2], now)) self.metrics.coverage_received++;
}

fn void ClientCore.on_verdict(&self, Msg* m)
{
	ClientStream* s = self.stream(m.f[0]);
	if (!s || !s.rx || !m.f[1] || !m.f[2])
	{
		self.metrics.upstream_invalid++;
		return;
	}
	bool accepted = m.f[3] != 0;
	if ((accepted && m.payload.len != DIGEST_SIZE) || (!accepted && m.payload.len != 0))
	{
		self.metrics.upstream_invalid++;
		return;
	}
	if (accepted)
	{
		self.metrics.verdicts_accepted++;
	}
	else
	{
		self.metrics.verdicts_rejected++;
	}
	Event e = {
		.type = EventType.VERDICT,
		.stream = s.id,
		.id = { m.f[1], s.id, m.f[2] },
		.element = (int)m.payload.len,
		.accepted = accepted,
		.payload = m.payload
	};
	self.emit(&e);
}

fn void ClientCore.on_grant(&self, Msg* m, long now)
{
	ulong publisher  = m.f[1];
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
	*g = {
		.used = true,
		.id = m.f[0],
		.publisher = publisher,
		.subscriber = subscriber,
		.group = m.f[3],
		.publisher_generation = m.f[4],
		.subscriber_generation = m.f[5],
		.lease_until = now + (long)m.f[6] * MS
	};
	Event e = {
		.type = EventType.GRANT,
		.stream = 0,
		.id = { publisher, 0, 0 },
		.subscriber = subscriber,
		.grant = g.id,
		.group = g.group
	};
	self.emit(&e);
	if (self.profile.on_grant) self.profile.on_grant(self.profile.context, self, g, now);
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

fn void ClientCore.on_peer_message(&self, int conn, Msg* m, long now)
{
	switch (m.type)
	{
		case MsgType.PREVIEW:
			OpId id = { m.f[1], m.f[2], m.f[3] };
			ClientStream* s = self.stream(id.stream);
			if (!s || !s.rx)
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
			Link* l = self.link_by_conn(conn);
			if (l) l.last_used = now;
			self.note_preview_route(route, now);
			if (m.flags != 0 || !s.rx.valid_payload(m.payload))
			{
				self.metrics.peer_invalid++;
				return;
			}
			(void)s.rx.on_element(id.session, id.sequence, m.payload, now, false);
		case MsgType.PEER_HELLO:
		case MsgType.PROBE:
		case MsgType.PROBE_REPLY:
			self.on_peer_record(conn, m, now);
		case MsgType.REPORT:
			// Only the subscriber of one of our outgoing routes, over its own link, reports on it.
			ClientGrant* g = self.grant(m.f[0]);
			if (!g || g.publisher != self.session || self.peer_conn(g.subscriber) != conn)
			{
				self.metrics.peer_invalid++;
				return;
			}
			if (self.profile.on_report)
			{
				self.profile.on_report(self.profile.context, self, g, (long)m.f[1], (long)m.f[2], (long)m.f[3], now);
			}
		default:
			// Authority, membership, grants, verdicts or coverage from a peer are never accepted.
			self.metrics.peer_invalid++;
	}
}

fn void ClientCore.on_relay(&self, Msg* m, long now)
{
	ClientStream* s = self.stream(m.f[1]);
	if (!s || !s.rx || m.flags != 0 || !m.f[0] || m.f[0] == self.session || !self.subscribed_to(
		s
	) || !s.rx.valid_payload(m.payload))
	{
		self.metrics.peer_invalid++;
		return;
	}
	self.metrics.relayed_received++;
	(void)s.rx.on_element(m.f[0], m.f[2], m.payload, now, true);
}

fn void ClientCore.service(&self, long now)
{
	if (self.profile.on_pre_service) self.profile.on_pre_service(self.profile.context, self, now);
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
	long interval = self.config.direct_preview ? SEC : self.config.reevaluate_interval;
	if (self.welcomed && self.server_rtt > 0 && now >= self.next_rtt_report)
	{
		self.next_rtt_report = now + interval;
		ulong rtt  = self.server_rtt > 0xFFFF_FFFF ? 0xFFFF_FFFF : (ulong)self.server_rtt;
		Msg report = msg(MsgType.RTT_REPORT, rtt);
		self.send(UPSTREAM, &report);
	}
	if (self.profile.on_service)
	{
		self.profile.on_service(self.profile.context, self, now);
		return;
	}
	self.service_links(now);
	if (self.config.direct_preview)
	{
		foreach (&l : self.links)
		{
			if (!l.used) continue;
			bool used = l.probing;
			foreach (&g : self.grants) if (g.used
				&& (g.publisher == l.session || g.subscriber == l.session)) used = true;
			if (!used && now - l.last_used > self.config.idle_demote) self.hangup(l);
		}
	}
}