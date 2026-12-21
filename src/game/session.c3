module game;

import enet;
import lmp;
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
}

struct Session
{
	Mode mode;
	enet::Host upstream;
	enet::Host peers;
	int peer_port;
	lmp::ClientCore* core;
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
}

fn bool Session.open(&self, String name, int port, Mode mode, lmp::Config config, lmp::ClientApp app, int peer_port = 0)
{
	*self = { .mode = mode, .config = config, .publication_group = shared::GLOBAL_GROUP, .peer_port = peer_port };
	self.deadline = clock::now() + time::ms(shared::CLIENT_TIMEOUT_MS);
	if (!self.upstream.open(name, port, 1, shared::CHANNELS, false, shared::PROTOCOL_VERSION)) return false;
	if (mode.peers() && !self.peers.listen(PEER_SLOTS, shared::CHANNELS, &self.peer_port))
	{
		self.upstream.close();
		return false;
	}
	char flags = mode == Mode.RELAY ? lmp::MODE_RELAY : mode.peers() ? lmp::MODE_PEERS : 0;
	self.core = mem::new(lmp::ClientCore);
	self.core.init(config, flags, (ushort)self.peer_port, app);
	if (mode.peers())
	{
		lmp::Selection selection = mode == Mode.MESH ? lmp::Selection.MESH : mode == Mode.RANDOM ? lmp::Selection.RANDOM : lmp::Selection.ADAPTIVE;
		self.core.discovery.enable(selection, (ulong)clock::now() ^ (ulong)self.peer_port);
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
	if (self.core)
	{
		self.core.free();
		mem::free(self.core);
		self.core = null;
	}
}

fn lmp::CoveredRx* Session.movement(&self)
{
	lmp::ClientStream* s = self.core.stream(shared::MOVEMENT_STREAM);
	return s ? s.covered : null;
}

fn void Session.on_upstream_connected(&self)
{
	self.core.start();
	self.core.subscribe(shared::GLOBAL_GROUP, lmp::ROLE_PUBLISH);
	self.core.subscribe(shared::GLOBAL_GROUP, lmp::ROLE_SUBSCRIBE);
	self.core.subscribe(shared::LIST_GROUP, lmp::ROLE_SUBSCRIBE);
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
				else if (event.channel > shared::SNAPSHOT_CHANNEL)
				{
					self.core.on_receive(lmp::UPSTREAM, event.channel, bytes, now);
				}
			default:
		}
	}
	if (clock::now() > self.deadline) return PollResult.FAILED;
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
	self.core.service(shared::now_us());
	self.flush();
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
			if (!self.core.discovery.on_peer_connected(self.core, conn, event.data, ipv4, (ushort)port, now))
			{
				self.peers.drop(event.slot);
			}
		case enet::DISCONNECT:
			self.core.peer_lost(conn);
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
	while (lmp::Dial* dial = self.core.discovery.next_dial())
	{
		int slot = self.peers.connect(dial.ipv4, dial.port, shared::CHANNELS, lmp::PEER_VERSION);
		self.core.discovery.dialed(self.core, dial, slot >= 0 ? slot + 1 : -1, now);
		peer_traffic = true;
	}
	while (true)
	{
		int conn = self.core.discovery.next_hangup();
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
// delayed) upstream send cursor. Returns the number of routes that got the batch.
fn int Session.preview_inputs(&self, long newest, MoveInput[] inputs)
{
	if (!self.mode.peers() || !inputs.len) return 0;
	char[shared::INPUT_HISTORY] codes;
	for (int i = 0; i < inputs.len; i++) codes[i] = (char)shared::direction_code(inputs[i]);
	int sent = self.core.preview_covered(shared::MOVEMENT_STREAM, self.publication_group, (ulong)newest, 1, codes[:inputs.len]);
	if (sent) self.flush();
	return sent;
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
}

fn SessionStats stats(Session* session, RemoteView* remote)
{
	SessionStats s = { .mode = session.mode, .server_rtt_ms = -1, .peer_rtt_ms = -1, .lead_ms = -1 };
	if (!session.core) return s;
	s.outgoing = session.core.direction_count(true);
	s.incoming = session.core.direction_count(false);
	s.candidates = session.core.discovery.candidate_count();
	uint rtt;
	uint variance;
	if (session.upstream.is_open() && session.upstream.rtt(0, &rtt, &variance)) s.server_rtt_ms = rtt;
	s.peer_rtt_ms = session.core.discovery.best_rtt_ms();
	s.lead_ms = session.core.discovery.mean_lead_ms();
	lmp::CoveredRx* rx = session.movement();
	if (rx)
	{
		for (int i = 0; i < rx.publisher_count; i++)
		{
			lmp::CoveredPublisher* p = rx.publishers[i];
			if (p.newest > p.coverage) s.pending += (long)(p.newest - p.coverage);
		}
		s.expired = rx.metrics.expired;
		s.previews = rx.metrics.fresh;
	}
	s.corrections = remote.metrics.corrections;
	s.fallbacks = remote.metrics.fallbacks;
	return s;
}
