package com.mmujtabamain.lmpnetplay.lmp;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Server side of the LMP direct-preview profile (docs/spec/lmp.md section 9): sessions,
 * application-decided interests as group memberships, paired introductions, server-decided
 * directed grants with leases, coverage, timing. The server never forwards previews itself and
 * is the only party that can grant membership or routes.
 *
 * <p>Every publisher has one group: its own session ID. "B is interested in A" means B subscribes
 * to A's group. The application (Minecraft entity tracking in the mod) decides interest.
 */
public final class LmpServer {
	/** Sends one record to a connection on a channel. */
	public interface Sink {
		void send(int conn, int channel, byte[] record);
	}

	public static final long MOVEMENT_STREAM = 1;
	/** Decided operations (spec 9.8): SPECULATIVE, one decision each. */
	public static final long OPERATION_STREAM = 2;
	/** An operation's payload is a kind byte and what its preview needs. */
	public static final int MAX_OPERATION = 64;

	public static final class Session {
		public final int conn;
		public final long id;
		public final int player;
		public final int ipv4;
		public final int port;
		public int mode;
		public int peerPort;
		public int outgoingCap = 4;   // as the client asked in HELLO; the server's own cap also applies
		public int incomingCap = 4;
		public long rtt;       // client-reported RTT to the server, microseconds
		public boolean hello;
		long generation;       // membership generation counter for this session
		final Map<Long, Long> subscribed = new HashMap<>(); // group -> generation
		long publishGeneration;
		boolean operationsOffered;
		long operation;        // the newest submitted operation
		int operationKind;
		boolean undecided;
		long revision;

		Session(int conn, long id, int player, int ipv4, int port) {
			this.conn = conn;
			this.id = id;
			this.player = player;
			this.ipv4 = ipv4;
			this.port = port;
		}

		public boolean operations() {
			return hello && (mode & Lmp.MODE_OPERATIONS) != 0;
		}

		int present() {
			return Lmp.PRESENT | (operations() ? Lmp.PRESENT_OPERATIONS : 0);
		}

		public boolean peers() {
			return hello && (mode & Lmp.MODE_PEERS) != 0 && peerPort != 0;
		}
	}

	public static final class Grant {
		public final long id;
		public final Session publisher;
		public final Session subscriber;
		public final long group;
		long leaseUntil;

		Grant(long id, Session publisher, Session subscriber, long group, long leaseUntil) {
			this.id = id;
			this.publisher = publisher;
			this.subscriber = subscriber;
			this.group = group;
			this.leaseUntil = leaseUntil;
		}
	}

	static final class Pair {
		final long id;
		final Session a;
		final Session b;
		long expires;
		long rtt = -1;  // measured direct RTT, microseconds, once a side reports PROBE_DONE
		boolean ok;

		Pair(long id, Session a, Session b, long expires) {
			this.id = id;
			this.a = a;
			this.b = b;
			this.expires = expires;
		}

		Session other(Session s) {
			return s == a ? b : a;
		}
	}

	public static final class Metrics {
		public long invalid;
		public long introductions;
		public long grants;
		public long revocations;
		public long declined;
		public long coverage;
		public long relayed;
		public long accepted;
		public long rejected;
	}

	private final Sink sink;
	private final long run;
	public final LmpConfig config;
	private long nextSession;
	private long nextGrant;
	private long nextPair;
	private final Map<Integer, Session> byConn = new HashMap<>();
	private final Map<Long, Session> byId = new HashMap<>();
	private final Map<Long, Grant> grants = new HashMap<>();
	private final Map<Long, Pair> pairs = new HashMap<>();
	/** Unordered session pairs with a measured direct path (key: lower id, higher id). */
	private final Map<String, Pair> measured = new HashMap<>();
	public final Metrics metrics = new Metrics();
	/** LMP switched off on this server: no introductions or grants, existing grants revoked. */
	public boolean paused;
	public long serverWait;       // mean wait between receiving an action and other clients seeing it
	public long processingDelay;

	public LmpServer(LmpConfig config, long run, Sink sink) {
		this.config = config;
		this.run = run & 0xFFFF_FFFFL;
		this.sink = sink;
	}

	public Session session(int conn) {
		return byConn.get(conn);
	}

	public Session sessionById(long id) {
		return byId.get(id);
	}

	public List<Grant> grants() {
		return new ArrayList<>(grants.values());
	}

	private void send(Session s, Msg m) {
		byte[] bytes = Codec.encode(m);
		if (bytes != null && s.hello) sink.send(s.conn, m.type.channel, bytes);
	}

	/** A transport connection joined: a fresh 64-bit session incarnation scoped to this run. */
	public long connect(int conn, int player, int ipv4, int port) {
		long id = (run << 32) | ++nextSession;
		Session s = new Session(conn, id, player, ipv4, port);
		byConn.put(conn, s);
		byId.put(id, s);
		return id;
	}

	/** The connection closed: every grant, membership and introduction of the session goes. */
	public void disconnect(int conn) {
		Session s = byConn.remove(conn);
		if (s == null) return;
		byId.remove(s.id);
		for (Grant g : grants()) if (g.publisher == s || g.subscriber == s) revoke(g, Lmp.REVOKE_SESSION);
		pairs.values().removeIf(p -> p.a == s || p.b == s);
		measured.values().removeIf(p -> p.a == s || p.b == s);
		for (Session other : byId.values()) {
			if (other.subscribed.remove(s.id) != null) {
				send(other, new Msg(MsgType.SUBSCRIPTION, s.id, Lmp.ROLE_SUBSCRIBE, 0, Lmp.SUB_REMOVED));
			}
			send(other, new Msg(MsgType.PLAYER, s.id, s.player & 0xFFFF_FFFFL, 0));
		}
	}

	/** A record from a client's upstream connection. */
	public void receive(int conn, int channel, byte[] bytes, long now) {
		Session s = byConn.get(conn);
		Msg m = s == null ? null : Codec.decode(bytes, channel);
		if (m == null) {
			metrics.invalid++;
			return;
		}
		if (!s.hello && m.type != MsgType.HELLO) {
			metrics.invalid++;
			return;
		}
		switch (m.type) {
			case HELLO -> hello(s, m);
			case RTT_REPORT -> s.rtt = m.f[0];
			case PROBE_DONE -> probeDone(s, m, now);
			case SUBMIT -> submit(s, m);
			case RENEW -> {
				for (long id : m.list) {
					Grant g = grants.get(id);
					if (g != null && (g.publisher == s || g.subscriber == s)) g.leaseUntil = now + config.lease;
				}
			}
			case RELEASE -> {
				Grant g = grants.get(m.f[0]);
				if (g != null && (g.publisher == s || g.subscriber == s)) revoke(g, Lmp.REVOKE_RELEASED);
			}
			case REPORT -> {
				// Per-route aggregates are informational for the server.
			}
			default -> metrics.invalid++;
		}
	}

	private void hello(Session s, Msg m) {
		boolean operations = s.operations();
		s.mode = (int) m.f[0];
		s.peerPort = (int) m.f[1];
		long caps = m.f[2];
		int out = (int) (caps >> 16 & 0xFF), in = (int) (caps >> 8 & 0xFF), physical = (int) (caps & 0xFF);
		if (out > 0 && in > 0 && physical > 0) {
			s.outgoingCap = out;
			s.incomingCap = in;
		}
		if (s.hello) {
			if (s.operations() != operations) {
				offerOperations(s);
				for (Session other : byId.values()) if (other != s) send(other, player(s));
			}
			// A later HELLO changes the mode, peer port and caps (spec 6): settings changed live.
			if (!s.peers()) {
				for (Grant g : grants()) if (g.publisher == s || g.subscriber == s) revoke(g, Lmp.REVOKE_RELEASED);
				pairs.values().removeIf(p -> p.a == s || p.b == s);
				measured.values().removeIf(p -> p.a == s || p.b == s);
			}
			return;
		}
		s.hello = true;
		send(s, new Msg(MsgType.WELCOME, s.id, s.player & 0xFFFF_FFFFL, s.ipv4 & 0xFFFF_FFFFL, s.port));
		// The movement stream: COVERED, element payloads, any publisher group.
		send(s, new Msg(MsgType.STREAM, MOVEMENT_STREAM, Lmp.POLICY_COVERED, LmpClient.MAX_BATCH));
		offerOperations(s);
		// Publishing in its own group.
		s.publishGeneration = ++s.generation;
		send(s, new Msg(MsgType.SUBSCRIPTION, s.id, Lmp.ROLE_PUBLISH, s.publishGeneration, Lmp.SUB_OK));
		send(s, new Msg(MsgType.SERVER_TIMING, MOVEMENT_STREAM, serverWait, processingDelay));
		for (Session other : byId.values()) {
			if (other == s || !other.hello) continue;
			send(other, player(s));
			send(s, player(other));
		}
	}

	private static Msg player(Session s) {
		return new Msg(MsgType.PLAYER, s.id, s.player & 0xFFFF_FFFFL, s.present());
	}

	private void offerOperations(Session s) {
		if (!s.operations() || s.operationsOffered) return;
		s.operationsOffered = true;
		send(s, new Msg(MsgType.STREAM, OPERATION_STREAM, Lmp.POLICY_SPECULATIVE, MAX_OPERATION));
	}

	/**
	 * SUBMIT names the operation the application's next packet carries (spec 9.8). It is a marker:
	 * nothing is executed here. The application takes it with {@link #open} when it handles that
	 * packet and answers with {@link #decide}.
	 */
	private void submit(Session s, Msg m) {
		if (!s.operations() || m.f[0] != s.id || m.f[1] != OPERATION_STREAM || m.f[2] <= s.operation ||
			m.payload.length == 0 || m.payload.length > MAX_OPERATION) {
			metrics.invalid++;
			return;
		}
		if (s.undecided) decide(s.conn, s.operation, false); // its packet never came
		s.operation = m.f[2];
		s.operationKind = m.payload[0] & 0xFF;
		s.undecided = true;
		if (!relay || paused) return;
		Msg r = new Msg(MsgType.RELAY, s.id, OPERATION_STREAM, s.operation).payload(m.payload);
		for (Session o : byId.values()) {
			if (o == s || !o.operations() || (o.mode & Lmp.MODE_RELAY) == 0 || !o.subscribed.containsKey(s.id)) continue;
			send(o, r);
			metrics.relayed++;
		}
	}

	/** The undecided operation of this kind whose packet the application is handling now, or 0. */
	public long open(int conn, int kind) {
		Session s = byConn.get(conn);
		return s != null && s.undecided && s.operationKind == kind ? s.operation : 0;
	}

	/**
	 * The server's answer to an operation, once: accepted (call this right before running it, so
	 * that every result follows on the same ordered path; then {@link #complete}) or rejected (it
	 * will not run). An accepted operation may turn out to have no result at all.
	 */
	public void decide(int conn, long operation, boolean accept) {
		Session p = byConn.get(conn);
		if (p == null || !p.undecided || p.operation != operation) return;
		p.undecided = false;
		Msg m = accept
			? new Msg(MsgType.CANONICAL, ++p.revision, Lmp.OUTCOME_ACCEPTED, p.id, OPERATION_STREAM, operation)
			: new Msg(MsgType.REJECT, p.id, OPERATION_STREAM, operation, 0);
		if (accept) metrics.accepted++;
		else metrics.rejected++;
		send(p, m);
		for (Session s : byId.values()) if (s != p && s.operations() && s.subscribed.containsKey(p.id)) send(s, m);
	}

	/** Every result of this accepted operation, and of those before it, has been sent to the viewers. */
	public void complete(int conn, long operation) {
		Session p = byConn.get(conn);
		if (p == null || operation <= 0) return;
		Msg m = new Msg(MsgType.COVERAGE, OPERATION_STREAM, p.id, operation);
		for (Session s : byId.values()) if (s != p && s.operations() && s.subscribed.containsKey(p.id)) send(s, m);
	}

	/**
	 * The application says whether {@code subscriber} should see {@code publisher}'s actions
	 * (the mod: Minecraft entity tracking started or stopped). Interest is a membership: the
	 * subscriber joins or leaves the publisher's group; a direct route follows if it pays.
	 */
	public void interest(int publisherConn, int subscriberConn, boolean on, long now) {
		Session p = byConn.get(publisherConn), s = byConn.get(subscriberConn);
		if (p == null || s == null || p == s || !p.hello || !s.hello) return;
		if (on) {
			if (s.subscribed.containsKey(p.id)) return;
			long generation = ++s.generation;
			s.subscribed.put(p.id, generation);
			send(s, new Msg(MsgType.SUBSCRIPTION, p.id, Lmp.ROLE_SUBSCRIBE, generation, Lmp.SUB_OK));
			consider(p, s, now);
		} else {
			if (s.subscribed.remove(p.id) == null) return;
			send(s, new Msg(MsgType.SUBSCRIPTION, p.id, Lmp.ROLE_SUBSCRIBE, 0, Lmp.SUB_REMOVED));
			for (Grant g : grants()) if (g.publisher == p && g.subscriber == s) revoke(g, Lmp.REVOKE_MEMBERSHIP);
		}
	}

	public boolean interested(int publisherConn, int subscriberConn) {
		Session p = byConn.get(publisherConn), s = byConn.get(subscriberConn);
		return p != null && s != null && s.subscribed.containsKey(p.id);
	}

	private static String key(Session a, Session b) {
		return a.id < b.id ? a.id + ":" + b.id : b.id + ":" + a.id;
	}

	/** Introduce the pair if it has no measured path yet; grant if the path is measured and pays. */
	private void consider(Session p, Session s, long now) {
		if (paused) return;
		if (!p.peers() || !s.peers()) return;
		Pair known = measured.get(key(p, s));
		if (known != null) {
			if (known.ok) maybeGrant(p, s, known.rtt, now);
			return;
		}
		for (Pair pair : pairs.values()) if ((pair.a == p && pair.b == s) || (pair.a == s && pair.b == p)) return;
		long probes = pairs.values().stream().filter(x -> x.a == p || x.b == p).count();
		long probesS = pairs.values().stream().filter(x -> x.a == s || x.b == s).count();
		if (probes >= config.probeBudget || probesS >= config.probeBudget) {
			metrics.declined++;
			return;
		}
		Pair pair = new Pair((run << 32) | ++nextPair, p, s, now + config.probeTimeout);
		pairs.put(pair.id, pair);
		long expiry = config.probeTimeout / Lmp.MS;
		send(p, new Msg(MsgType.INTRODUCTION, pair.id, s.id, s.ipv4 & 0xFFFF_FFFFL, s.peerPort, expiry, p.id < s.id ? 1 : 0));
		send(s, new Msg(MsgType.INTRODUCTION, pair.id, p.id, p.ipv4 & 0xFFFF_FFFFL, p.peerPort, expiry, s.id < p.id ? 1 : 0));
		metrics.introductions++;
	}

	private void probeDone(Session s, Msg m, long now) {
		Pair pair = pairs.get(m.f[0]);
		if (pair == null || (pair.a != s && pair.b != s) || pair.other(s).id != m.f[1]) return;
		pairs.remove(pair.id);
		pair.ok = m.f[3] != 0;
		pair.rtt = m.f[2];
		pair.expires = now + config.staleMeasurement;
		measured.put(key(pair.a, pair.b), pair);
		if (!pair.ok) return;
		// Either direction whose subscriber is interested gets a route if it pays.
		if (pair.b.subscribed.containsKey(pair.a.id)) maybeGrant(pair.a, pair.b, pair.rtt, now);
		if (pair.a.subscribed.containsKey(pair.b.id)) maybeGrant(pair.b, pair.a, pair.rtt, now);
	}

	/**
	 * Estimated saving of the direct path, one way: (publisher -> server) + server wait +
	 * (server -> subscriber) - (publisher -> subscriber). A route is granted from enterSaving up.
	 */
	public long saving(Session p, Session s, long directRtt) {
		return p.rtt / 2 + serverWait + processingDelay + s.rtt / 2 - directRtt / 2;
	}

	private void maybeGrant(Session p, Session s, long rtt, long now) {
		if (paused) return;
		for (Grant g : grants.values()) if (g.publisher == p && g.subscriber == s) return;
		Long subGen = s.subscribed.get(p.id);
		if (subGen == null) return;
		// The subscriber's mode picks the rule: adaptive needs a measured saving; random takes any
		// reachable peer within caps; mesh takes every reachable peer.
		boolean mesh = (s.mode & Lmp.MODE_MESH) != 0, random = (s.mode & Lmp.MODE_RANDOM) != 0;
		if (!mesh && !random && saving(p, s, rtt) < config.enterSaving) return;
		long out = grants.values().stream().filter(g -> g.publisher == p).count();
		long in = grants.values().stream().filter(g -> g.subscriber == s).count();
		if (!mesh && (out >= Math.min(p.outgoingCap, config.outgoingCap) || in >= Math.min(s.incomingCap, config.incomingCap))) {
			metrics.declined++;
			return;
		}
		Grant g = new Grant((run << 32) | ++nextGrant, p, s, p.id, now + config.lease);
		grants.put(g.id, g);
		Msg m = new Msg(MsgType.GRANT, g.id, p.id, s.id, p.id, p.publishGeneration, subGen, config.lease / Lmp.MS);
		send(p, m);
		send(s, m);
		metrics.grants++;
	}

	private void revoke(Grant g, int reason) {
		if (grants.remove(g.id) == null) return;
		Msg m = new Msg(MsgType.REVOKE, g.id, reason);
		send(g.publisher, m);
		send(g.subscriber, m);
		metrics.revocations++;
	}

	/**
	 * The publisher's authoritative state up to {@code sequence} was just sent to its subscribers
	 * on the ordered upstream channel (the mod: after the vanilla entity update). Every preview at
	 * or below that sequence is settled.
	 */
	public void coverage(int publisherConn, long sequence) {
		Session p = byConn.get(publisherConn);
		if (p == null || sequence == 0) return;
		Msg m = new Msg(MsgType.COVERAGE, MOVEMENT_STREAM, p.id, sequence);
		for (Session s : byId.values()) {
			if (s.subscribed.containsKey(p.id)) {
				send(s, m);
				metrics.coverage++;
			}
		}
	}

	/** Whether the server forwards actions to relay-mode subscribers (the server window's relay switch). */
	public boolean relay = true;

	/**
	 * Relay mode (spec 7.2, server-relayed previews): forwards a publisher's action element to
	 * every interested subscriber that asked for relay in HELLO, as soon as it arrives. Carries
	 * no authority: the subscriber settles it by COVERAGE like a direct preview.
	 */
	public void relay(int publisherConn, long sequence, byte[] element) {
		Session p = byConn.get(publisherConn);
		if (!relay || paused || p == null || !p.hello || sequence == 0 || element.length == 0 || element.length > 127) return;
		Msg m = new Msg(MsgType.RELAY, p.id, MOVEMENT_STREAM, sequence).flags(Lmp.FLAG_COVERED | element.length).payload(element);
		for (Session s : byId.values()) {
			if (s != p && (s.mode & Lmp.MODE_RELAY) != 0 && s.subscribed.containsKey(p.id)) {
				send(s, m);
				metrics.relayed++;
			}
		}
	}

	public void advertiseTiming() {
		for (Session s : byId.values()) send(s, new Msg(MsgType.SERVER_TIMING, MOVEMENT_STREAM, serverWait, processingDelay));
	}

	public void service(long now) {
		if (paused) {
			for (Grant g : grants()) revoke(g, Lmp.REVOKE_RELEASED);
			pairs.clear();
			return;
		}
		for (Grant g : grants()) if (g.leaseUntil <= now) revoke(g, Lmp.REVOKE_LEASE);
		pairs.values().removeIf(p -> p.expires <= now);
		Iterator<Pair> it = measured.values().iterator();
		while (it.hasNext()) {
			Pair p = it.next();
			if (p.expires <= now) it.remove();
		}
		// A measured pair that was not worth a route yet is reconsidered as RTTs change.
		Set<String> seen = new HashSet<>();
		for (Session s : byId.values()) {
			for (long publisher : s.subscribed.keySet()) {
				Session p = byId.get(publisher);
				if (p == null || !seen.add(p.id + ">" + s.id)) continue;
				consider(p, s, now);
			}
		}
	}
}
