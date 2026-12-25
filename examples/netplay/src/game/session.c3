module game;

import enet;
import lmp;
import lmp_full;
import shared;
import std::core::mem;
import std::io;
import std::time;
import std::time::clock;

// One LMP client session of the movement demo. It owns two ENet hosts: the upstream host with
// exactly one peer, the server, and (in peer modes) a peer host bound to its own port for direct
// links. Upstream work is always serviced before peer work, and a peer flood is bounded per
// iteration, so optional traffic can never delay the server's snapshots or control messages.

enum Mode
{
	SERVER,    // server-only: current prediction and interpolation
	RELAY,     // server-relayed preview: the server forwards inputs on receipt
	MESH,      // full mesh of direct previews regardless of benefit
	RANDOM,    // bounded random peers without scoring
	ADAPTIVE,  // bounded discovery with path measurement and replacement
}

fn String Mode.name(self)
{
	switch (self)
	{
		case SERVER: return "server";
		case RELAY: return "relay";
		case MESH: return "mesh";
		case RANDOM: return "random";
		case ADAPTIVE: return "adaptive";
	}
}

fn bool parse_mode(String value, Mode* mode)
{
	Mode[5] all = { Mode.SERVER, Mode.RELAY, Mode.MESH, Mode.RANDOM, Mode.ADAPTIVE };
	foreach (candidate : all)
	{
		if (candidate.name() == value)
		{
			*mode = candidate;
			return true;
		}
	}
	return false;
}

fn bool Mode.peers(self) => self == Mode.MESH || self == Mode.RANDOM || self == Mode.ADAPTIVE;

const int UPSTREAM_EVENTS_PER_ITERATION = 64;
const int PEER_EVENTS_PER_ITERATION = 32;
const int PEER_SLOTS = 12; // 8 active links + 2 probes + 2 pending inbound

enum PollResult
{
	NOTHING,
	SNAPSHOT,
	FAILED,
}

struct SessionMetrics
{
	long upstream_events;
	long peer_events;
	long peer_bounded;     // iterations that hit the peer event bound
	long send_failures;
	long cell_changes;
	enet::Traffic upstream_traffic;
	enet::Traffic peer_traffic;
}

struct Session
{
	Mode mode;
	enet::Host upstream;
	enet::Host peers;
	int peer_port;
	lmp::ClientCore* core;
	lmp_full::Discovery* full;
	bool started;
	int id;
	long sent;
	long applied;
	long tick;
	Clock deadline;
	WorldState world;
	bool lost;
	ulong publication_group;
	SessionMetrics metrics;
	lmp::Config config;
	long next_measure;
	long reported_drops;
	bool spatial;
	long group_since;     // first sequence published in the current publication group
	lmp::ClientApp app;   // consumer callback, wrapped by the preview store
	PreviewStore preview;
}

// Core events feed the consumer-owned preview store first, then the caller's callback.
fn void session_on_event(void* context, lmp::Event* e)
{
	Session* session = (Session*)context;
	if (e.stream == shared::MOVEMENT_STREAM)
	{
		switch (e.type)
		{
			case lmp::EventType.PREVIEW:
				(void)session.preview.on_preview(e.id.session, e.id.sequence, e.payload, shared::now_us());
			case lmp::EventType.COVERAGE:
				session.preview.on_coverage(e.id.session, e.id.sequence);
			case lmp::EventType.DISCARD:
				session.preview.discard(e.id.session);
			default:
		}
	}
	if (session.app.on_event) session.app.on_event(session.app.context, e);
}

fn bool Session.open(&self, String name, int port, Mode mode, lmp::Config config, lmp::ClientApp app, int peer_port = 0,
	bool spatial = false, bool snapshots_only = false)
{
	if (snapshots_only && mode != Mode.SERVER) return false;
	*self = { .mode = mode, .config = config, .publication_group = shared::GLOBAL_GROUP, .peer_port = peer_port,
		.spatial = spatial, .app = app };
	self.preview.init(shared::MOVEMENT_STREAM);
	self.deadline = clock::now() + time::ms(shared::CLIENT_TIMEOUT_MS);
	if (!self.upstream.open(name, port, 1, shared::CHANNELS, false, shared::PROTOCOL_VERSION)) return false;
	// The GUI can emulate a client without LMP in server mode.
	if (snapshots_only) return true;
	if (mode.peers() && !self.peers.listen(PEER_SLOTS, shared::CHANNELS, &self.peer_port))
	{
		self.upstream.close();
		return false;
	}
	char flags = mode == Mode.RELAY ? lmp::MODE_RELAY : mode.peers() ? lmp::MODE_PEERS : 0;
	self.core = mem::new(lmp::ClientCore);
	self.core.init(config, flags, (ushort)self.peer_port, { .context = self, .on_event = &session_on_event });
	if (mode.peers())
	{
		lmp_full::Selection selection = mode == Mode.MESH ? lmp_full::Selection.MESH : mode == Mode.RANDOM ? lmp_full::Selection.RANDOM : lmp_full::Selection.ADAPTIVE;
		self.full = mem::new(lmp_full::Discovery);
		self.full.attach(self.core, selection, (ulong)clock::now() ^ (ulong)self.peer_port);
	}
	return true;
}

fn void Session.close(&self)
{
	if (self.upstream.is_open())
	{
		self.upstream.drop(0);
		self.upstream.close();
	}
	self.peers.close();
	if (self.full)
	{
		mem::free(self.full);
		self.full = null;
	}
	if (self.core)
	{
		self.core.free();
		mem::free(self.core);
		self.core = null;
	}
	self.preview.free();
}

fn PreviewStore* Session.movement(&self)
{
	if (!self.core) return null;
	return &self.preview;
}

fn void Session.on_upstream_connected(&self)
{
	if (!self.core) return;
	self.core.start();
	// With spatial interests the server derives movement rights from the confirmed position.
	if (!self.spatial)
	{
		self.core.subscribe(shared::GLOBAL_GROUP, lmp::ROLE_PUBLISH);
		self.core.subscribe(shared::GLOBAL_GROUP, lmp::ROLE_SUBSCRIBE);
	}
	self.started = true;
}

// One service iteration. Returns SNAPSHOT when at least one newer snapshot was accepted (the
// latest is in self.world), FAILED when the upstream session is gone.
fn PollResult Session.poll(&self, uint timeout_ms)
{
	PollResult result = PollResult.NOTHING;
	bool activity;
	for (int i = 0; i < UPSTREAM_EVENTS_PER_ITERATION; i++)
	{
		enet::Event event;
		int kind = self.upstream.poll(&event, 0);
		if (kind < 0) return PollResult.FAILED;
		if (kind == 0) break;
		activity = true;
		self.metrics.upstream_events++;
		long now = shared::now_us();
		switch (kind)
		{
			case enet::CONNECT:
				self.on_upstream_connected();
			case enet::DISCONNECT:
				self.lost = true;
				return PollResult.FAILED;
			case enet::RECEIVE:
				char[] bytes = event.bytes[:event.data];
				if (event.channel == shared::SNAPSHOT_CHANNEL)
				{
					WorldState next;
					long ack;
					if (!shared::decode_snapshot(bytes, &next, &ack) || (self.id && self.id != next.self_id) ||
						ack < self.applied || ack > self.sent)
					{
						io::eprintn("Invalid snapshot from the server.");
						return PollResult.FAILED;
					}
					if (next.tick <= self.tick) continue;
					self.tick = next.tick;
					self.id = next.self_id;
					self.applied = ack;
					self.world = next;
					// Only valid server activity refreshes the server deadline.
					self.deadline = clock::now() + time::ms(shared::CLIENT_TIMEOUT_MS);
					result = PollResult.SNAPSHOT;
				}
				else if (self.core && event.channel > shared::SNAPSHOT_CHANNEL)
				{
					self.core.on_receive(lmp::UPSTREAM, event.channel, bytes, now);
				}
			default:
		}
	}
	if (clock::now() > self.deadline) return PollResult.FAILED;
	if (!self.core)
	{
		if (!activity && timeout_ms && result == PollResult.NOTHING) enet::wait(&self.upstream, &self.peers, timeout_ms);
		return result;
	}
	if (self.peers.is_open())
	{
		int handled;
		for (; handled < PEER_EVENTS_PER_ITERATION; handled++)
		{
			enet::Event event;
			int kind = self.peers.poll(&event, 0);
			if (kind <= 0) break;
			activity = true;
			self.metrics.peer_events++;
			self.on_peer_event(kind, &event, shared::now_us());
		}
		if (handled == PEER_EVENTS_PER_ITERATION) self.metrics.peer_bounded++;
	}
	long now = shared::now_us();
	if (now >= self.next_measure)
	{
		self.upstream.add_traffic(&self.metrics.upstream_traffic);
		self.peers.add_traffic(&self.metrics.peer_traffic);
		// Feed the transport's smoothed RTTs to the core: our own to the server, and each peer link's.
		self.next_measure = now + self.config.reevaluate_interval;
		uint rtt;
		uint variance;
		if (self.upstream.is_open() && self.upstream.rtt(0, &rtt, &variance)) self.core.set_server_rtt((long)rtt * lmp::MS, now);
		if (self.peers.is_open())
		{
			for (int slot = 0; slot < PEER_SLOTS; slot++)
			{
				if (self.peers.rtt(slot, &rtt, &variance)) self.core.on_link_rtt(slot + 1, (long)rtt * lmp::MS, now);
			}
		}
	}
	self.preview.service(now);
	self.core.service(now);
	self.flush();
	if (self.core.outbox.dropped > self.reported_drops)
	{
		// Failure path: a message that could not be encoded or queued is logged, never silent.
		io::eprintfn("lmp: %d protocol messages could not be encoded or queued",
			self.core.outbox.dropped - self.reported_drops);
		self.reported_drops = self.core.outbox.dropped;
	}
	if (!activity && timeout_ms && result == PollResult.NOTHING) enet::wait(&self.upstream, &self.peers, timeout_ms);
	return result;
}

fn void Session.on_peer_event(&self, int kind, enet::Event* event, long now)
{
	int conn = event.slot + 1;
	switch (kind)
	{
		case enet::CONNECT:
			uint ipv4;
			int port;
			(void)self.peers.address(event.slot, &ipv4, &port);
			if (!self.core.on_peer_connected(conn, event.data, ipv4, (ushort)port, now))
			{
				self.peers.drop(event.slot);
			}
		case enet::DISCONNECT:
			self.core.peer_lost(conn, event.data == 1);
		case enet::RECEIVE:
			self.core.on_receive(conn, event.channel, event.bytes[:event.data], now);
		default:
	}
}

// Moves queued protocol messages to their hosts: handle 0 is the server, handle k is peer slot k-1.
fn void Session.flush(&self)
{
	bool peer_traffic;
	while (lmp::Out* out = self.core.outbox.pop())
	{
		int delivery = (int)lmp::channel_delivery(out.channel).ordinal;
		bool ok;
		if (out.conn == lmp::UPSTREAM)
		{
			ok = self.upstream.deliver(0, out.channel, out.bytes[:out.length], delivery);
		}
		else if (self.peers.is_open())
		{
			ok = self.peers.deliver(out.conn - 1, out.channel, out.bytes[:out.length], delivery);
			peer_traffic = true;
		}
		if (!ok) self.metrics.send_failures++;
	}
	self.upstream.flush();
	if (!self.peers.is_open()) return;
	long now = shared::now_us();
	// Physical connections the protocol asked for or gave up.
	while (lmp::Dial* dial = self.core.next_dial())
	{
		int slot = self.peers.connect(dial.ipv4, dial.port, shared::CHANNELS, lmp::PEER_VERSION);
		self.core.dialed(dial, slot >= 0 ? slot + 1 : -1, now);
		peer_traffic = true;
	}
	while (true)
	{
		int conn = self.core.next_hangup();
		if (conn <= 0) break;
		self.peers.drop(conn - 1);
		self.core.peer_lost(conn);
	}
	if (peer_traffic) self.peers.flush();
}

// Sends the redundant input history upstream on the dedicated movement channel. The upstream
// submission is queued before any preview of the same inputs.
fn bool Session.send_inputs(&self, long sequence, MoveInput[] inputs)
{
	char[shared::INPUT_HEADER + shared::INPUT_HISTORY] bytes;
	int count = shared::encode_inputs(sequence, inputs, bytes[..]);
	if (!count || !self.upstream.send(0, shared::INPUT_CHANNEL, bytes[:count], false)) return false;
	self.sent = sequence;
	self.upstream.flush();
	return true;
}

// Previews freshly sampled inputs to every outgoing route, independently of the (possibly
// delayed) upstream send cursor. Each sampled direction is one element at its input sequence.
// Returns the number of routes that got the batch.
fn int Session.preview_inputs(&self, long newest, MoveInput[] inputs)
{
	if (!self.mode.peers() || !inputs.len) return 0;
	// Follow the publication group the server assigned. Batches are scoped to one publication
	// generation: samples from before a cell change are trimmed, the server history covers them.
	ulong group = self.core.publication_group(shared::MOVEMENT_STREAM);
	if (!group) return 0;
	if (group != self.publication_group)
	{
		self.publication_group = group;
		self.group_since = newest;
		self.metrics.cell_changes++;
	}
	int count = inputs.len;
	if (self.group_since && newest - count < self.group_since)
	{
		long keep = newest - self.group_since + 1;
		if (keep < count) count = (int)keep;
	}
	long now = shared::now_us();
	int routes;
	for (int i = 0; i < count; i++)
	{
		char[1] code = { (char)shared::direction_code(inputs[inputs.len - count + i]) };
		long sequence = newest - count + 1 + i;
		int sent = self.core.preview_element(shared::MOVEMENT_STREAM, group, (ulong)sequence, code[..], now);
		if (sent > routes) routes = sent;
	}
	if (routes) self.flush();
	return routes;
}

// Diagnostics for the optional panel. Unavailable measurements stay unknown (negative).
struct SessionStats
{
	Mode mode;
	int outgoing;
	int incoming;
	int candidates;
	long server_rtt_ms;
	long peer_rtt_ms;
	long lead_ms;
	long pending;
	long corrections;
	long expired;
	long previews;
	long fallbacks;
	int[8] routes_out;   // player IDs this client previews to
	int[8] routes_in;    // player IDs this client receives previews from
	int out_count;
	int in_count;
}

fn void append_ms(DString* out, String label, long value)
{
	if (value < 0)
	{
		out.appendf("%s unknown", label);
	}
	else
	{
		out.appendf("%s %d ms", label, value);
	}
}

fn void append_players(DString* out, int[] players)
{
	if (!players.len)
	{
		out.append("none");
		return;
	}
	foreach (i, p : players)
	{
		if (i) out.append(", ");
		out.appendf("%d", p);
	}
}

// The optional diagnostics panel as lines of text. Unavailable measurements read "unknown".
fn String SessionStats.describe(&self, Allocator allocator)
{
	DString out;
	out.init(allocator, 256);
	out.appendf("Mode %s · out %d · in %d · candidates %d\n", self.mode.name(), self.outgoing, self.incoming, self.candidates);
	out.append("Routes to ");
	append_players(&out, self.routes_out[:self.out_count]);
	out.append(" · from ");
	append_players(&out, self.routes_in[:self.in_count]);
	out.append("\n");
	append_ms(&out, "Server RTT", self.server_rtt_ms);
	out.append(" · ");
	append_ms(&out, "best peer RTT", self.peer_rtt_ms);
	out.append(" · ");
	append_ms(&out, "matched lead", self.lead_ms);
	out.appendf("\nPending %d · corrections %d · expired %d · fallbacks %d", self.pending, self.corrections, self.expired, self.fallbacks);
	return out.str_view();
}

fn SessionStats stats(Session* session, RemoteView* remote)
{
	SessionStats s = { .mode = session.mode, .server_rtt_ms = -1, .peer_rtt_ms = -1, .lead_ms = -1 };
	uint rtt;
	uint variance;
	if (session.upstream.is_open() && session.upstream.rtt(0, &rtt, &variance)) s.server_rtt_ms = rtt;
	if (!session.core) return s;
	s.outgoing = session.core.direction_count(true);
	s.incoming = session.core.direction_count(false);
	if (session.full)
	{
		s.candidates = session.full.candidate_count();
		s.peer_rtt_ms = session.full.best_rtt_ms();
		s.lead_ms = session.full.mean_lead_ms();
	}
	PreviewStore* rx = session.movement();
	if (rx)
	{
		for (int i = 0; i < rx.publisher_count; i++)
		{
			PreviewPublisher* p = rx.publishers[i];
			if (p.newest > p.coverage) s.pending += (long)(p.newest - p.coverage);
		}
		s.expired = rx.metrics.expired;
		s.previews = rx.metrics.previews;
	}
	s.corrections = remote.metrics.corrections;
	s.fallbacks = remote.metrics.fallbacks;
	lmp::ClientCore* core = session.core;
	foreach (&g : core.grants)
	{
		if (!g.used) continue;
		if (g.publisher == core.session && s.out_count < s.routes_out.len) s.routes_out[s.out_count++] = core.player_of(g.subscriber);
		if (g.subscriber == core.session && s.in_count < s.routes_in.len) s.routes_in[s.in_count++] = core.player_of(g.publisher);
	}
	return s;
}
