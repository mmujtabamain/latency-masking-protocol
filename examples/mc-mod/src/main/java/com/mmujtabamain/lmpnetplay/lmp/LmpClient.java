package com.mmujtabamain.lmpnetplay.lmp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client side of the LMP direct-preview profile (docs/spec/lmp.md section 9): the upstream
 * session, memberships, introductions, peer links with their hello handshake and RTT probes,
 * directed grants, COVERED preview batches and their coverage.
 *
 * <p>The core does no I/O. The adapter moves records ({@link Host}) and reports peer link
 * events; {@code now} is a monotonic time in microseconds.
 */
public final class LmpClient {
	/** What the core asks of its transport adapter. */
	public interface Host {
		void sendUpstream(int channel, byte[] record);

		/** Sends on a peer link; returns false when the link cannot take it now. */
		boolean sendPeer(int link, int channel, byte[] record);

		/** Opens a peer link to ipv4:port (host byte order); the adapter later calls {@link #peerConnected}. */
		void dial(long pair, int ipv4, int port);

		void hangup(int link);
	}

	/** Largest COVERED batch payload: three elements of at most 127 bytes. */
	public static final int MAX_BATCH = 3 * 127;
	public static final int PROBES = 3;
	public static final int RING = 64;

	public static final class Grant {
		public final long id;
		public final long publisher;
		public final long subscriber;
		public final long group;
		public final long subscriberGeneration;
		public long lastPreview;
		long renewAt;

		Grant(long id, long publisher, long subscriber, long group, long subscriberGeneration) {
			this.id = id;
			this.publisher = publisher;
			this.subscriber = subscriber;
			this.group = group;
			this.subscriberGeneration = subscriberGeneration;
		}
	}

	static final class Intro {
		final long pair;
		final long partner;
		final int ipv4;
		final int port;
		final long expires;
		final boolean initiator;

		Intro(long pair, long partner, int ipv4, int port, long expires, boolean initiator) {
			this.pair = pair;
			this.partner = partner;
			this.ipv4 = ipv4;
			this.port = port;
			this.expires = expires;
			this.initiator = initiator;
		}
	}

	public static final class Link {
		public final int id;
		public long pair;
		public long session;   // the partner, once known
		public boolean ready;  // a valid PEER_HELLO arrived
		boolean helloSent;
		public long rtt = -1;
		final long since;
		long lastUsed;
		boolean probing;
		int probesSent;
		final long[] nonces = new long[PROBES];
		final long[] sentAt = new long[PROBES];
		final long[] samples = new long[PROBES];
		int replies;
		long nextProbe;
		long probeDeadline;

		Link(int id, long since) {
			this.id = id;
			this.since = since;
			this.lastUsed = since;
		}
	}

	/** One publisher's COVERED state at this receiver. */
	public static final class Publisher {
		public final long session;
		public long coverage;
		public long newest;
		public long newestArrived;
		public long lastRelayed;   // when the server last relayed one of its actions (relay mode)
		final long[] sequences = new long[RING];
		final byte[][] elements = new byte[RING][];
		final long[] arrived = new long[RING];

		Publisher(long session) {
			this.session = session;
		}

		/** The element received for {@code seq}, covered or not, or null when it is no longer kept. */
		public byte[] elementAt(long seq) {
			int slot = (int) (seq % RING);
			return seq > 0 && sequences[slot] == seq ? elements[slot] : null;
		}

		/** The newest previewed element above coverage, or null. */
		public byte[] latest(long now, long expiry) {
			if (newest <= coverage) return null;
			int slot = (int) (newest % RING);
			if (sequences[slot] != newest || now - arrived[slot] > expiry) return null;
			return elements[slot];
		}
	}

	public static final class Metrics {
		public long previewsSent;
		public long previewsReceived;
		public long duplicates;
		public long late;
		public long unauthorized;
		public long peerInvalid;
		public long hellosRejected;
		public long probeSuccesses;
		public long probeFailures;
		public long coverageReceived;
		public long relayedReceived;
		public long leadSum;      // summed (coverage arrival - preview arrival), microseconds
		public long leadCount;
		private final long[] samples = new long[RING];
		private final long[] sampledAt = new long[RING];

		void recordLead(long now, long lead) {
			int slot = (int)(leadCount % RING);
			sampledAt[slot] = now;
			samples[slot] = lead;
			leadSum += lead;
			leadCount++;
		}

		/** Average recent preview-to-coverage time in microseconds, or -1 when idle. */
		public long recentLead(long now) {
			long sum = 0;
			int count = 0;
			for (int i = 0; i < Math.min(leadCount, RING); i++) {
				if (now - sampledAt[i] >= Lmp.SEC) continue;
				sum += samples[i];
				count++;
			}
			return count == 0 ? -1 : sum / count;
		}
	}

	private final Host host;
	public final LmpConfig config;
	private boolean peers;
	private int mode;              // HELLO mode bits (spec 4.1, 9.7)
	private int peerPort;
	public long session;
	public int player;
	public long serverWait;
	public long rtt;               // to the server, microseconds, set by the adapter
	private long sequence;
	private final Map<Long, Long> memberships = new HashMap<>(); // subscribe group -> generation
	private long publishGroup;
	private long publishGeneration;
	private final Map<Long, Integer> players = new HashMap<>();  // session -> application player id
	private final Map<Long, Grant> grants = new HashMap<>();
	private final Map<Long, Intro> intros = new HashMap<>();
	private final Map<Integer, Link> links = new HashMap<>();
	private final Map<Long, Publisher> publishers = new HashMap<>();
	private final Map<Long, Long> revokedAt = new HashMap<>();
	private final List<byte[]> recent = new ArrayList<>();       // last elements for redundancy
	private final java.util.Set<Long> operationPeers = new java.util.HashSet<>(); // sessions that understand operations
	private boolean operationsOffered;
	private long operation;
	private Operations operations;
	private long nextRttReport;
	private long nextNonce = 1;
	public final Metrics metrics = new Metrics();

	public LmpClient(LmpConfig config, Host host, boolean peers) {
		this(config, host, peers ? Lmp.MODE_PEERS : 0);
	}

	/** {@code mode}: HELLO mode bits; direct links only with MODE_PEERS. */
	public LmpClient(LmpConfig config, Host host, int mode) {
		this.config = config;
		this.host = host;
		this.mode = mode;
		this.peers = (mode & Lmp.MODE_PEERS) != 0;
	}

	/** Plugs in how decided operations are shown and settled; without it stream 2 is not asked for. */
	public Operations operations(Operations.Handler handler) {
		return operations = new Operations(handler, config.operationExpiry);
	}

	public Operations operations() {
		return operations;
	}

	/** Introduces this client on the upstream connection. */
	public void hello(int peerPort) {
		this.peerPort = peerPort;
		int bits = peers && peerPort != 0 ? mode : mode & ~(Lmp.MODE_PEERS | Lmp.MODE_MESH | Lmp.MODE_RANDOM);
		if (operations == null) bits &= ~Lmp.MODE_OPERATIONS;
		send(new Msg(MsgType.HELLO, bits, peers ? peerPort : 0, config.packedCaps()));
	}

	public int mode() {
		return mode;
	}

	public boolean peers() {
		return peers;
	}

	/**
	 * Changes the mode while connected (a later HELLO, spec 6). Without MODE_PEERS every link is
	 * hung up and every grant and stored preview dropped at once, so remote players fall back to
	 * the server; relay previews stop when MODE_RELAY goes. Also re-sends the caps after a change.
	 */
	public void setMode(int bits, int port) {
		if ((bits & Lmp.MODE_PEERS) == 0) {
			grants.clear();
			intros.clear();
			for (Link l : links()) {
				links.remove(l.id);
				host.hangup(l.id);
			}
		}
		if ((bits & (Lmp.MODE_PEERS | Lmp.MODE_RELAY)) == 0 || (bits & Lmp.MODE_PEERS) != (mode & Lmp.MODE_PEERS)) publishers.clear();
		if ((bits & Lmp.MODE_OPERATIONS) == 0 && operations != null) operations.releaseAll();
		mode = bits;
		if (port != 0) peerPort = port;
		peers = (bits & Lmp.MODE_PEERS) != 0 && peerPort != 0;
		if (welcomed()) hello(peerPort);
	}

	/** All publishers this client holds previews of (direct or relayed). */
	public java.util.Collection<Publisher> publishers() {
		return publishers.values();
	}

	public boolean welcomed() {
		return session != 0;
	}

	public Integer playerOf(long session) {
		return players.get(session);
	}

	public Long sessionOf(int player) {
		for (Map.Entry<Long, Integer> e : players.entrySet()) if (e.getValue() == player) return e.getKey();
		return null;
	}

	public List<Grant> grants() {
		return new ArrayList<>(grants.values());
	}

	public List<Link> links() {
		return new ArrayList<>(links.values());
	}

	public Publisher publisher(long session) {
		return publishers.get(session);
	}

	/** True when the server relayed an action of {@code publisher} within {@code window}. */
	public boolean relayed(long publisher, long now, long window) {
		Publisher p = publishers.get(publisher);
		return p != null && p.lastRelayed != 0 && now - p.lastRelayed <= window;
	}

	/** True when a direct route delivered a preview of {@code publisher} within {@code window}. */
	public boolean direct(long publisher, long now, long window) {
		for (Grant g : grants.values()) {
			if (g.publisher == publisher && g.subscriber == session && g.lastPreview != 0 && now - g.lastPreview <= window) return true;
		}
		return false;
	}

	private void send(Msg m) {
		byte[] b = Codec.encode(m);
		if (b != null) host.sendUpstream(m.type.channel, b);
	}

	private boolean sendPeer(Link l, Msg m) {
		byte[] b = Codec.encode(m);
		if (b == null || !host.sendPeer(l.id, m.type.channel, b)) return false;
		l.lastUsed = Math.max(l.lastUsed, 0);
		return true;
	}

	private Link linkTo(long partner) {
		for (Link l : links.values()) if (l.ready && l.session == partner) return l;
		return null;
	}

	// ----------------------------------------------------------------------------------------
	// Upstream.

	public void receiveUpstream(int channel, byte[] bytes, long now) {
		Msg m = Codec.decode(bytes, channel);
		if (m == null) {
			metrics.peerInvalid++;
			return;
		}
		switch (m.type) {
			case WELCOME -> {
				session = m.f[0];
				player = (int) m.f[1];
			}
			case STREAM -> {
				if (m.f[0] == LmpServer.OPERATION_STREAM) operationsOffered = true;
			}
			case SUBSCRIBE, UNSUBSCRIBE, REPORT -> {
			}
			case SUBSCRIPTION -> subscription(m, now);
			case PLAYER -> {
				if ((m.f[2] & Lmp.PRESENT_OPERATIONS) != 0) operationPeers.add(m.f[0]);
				else operationPeers.remove(m.f[0]);
				if (m.f[2] != 0) players.put(m.f[0], (int) m.f[1]);
				else {
					if (operations != null) operations.forget(m.f[0]);
					players.remove(m.f[0]);
					publishers.remove(m.f[0]);
					forget(m.f[0]);
				}
			}
			case SERVER_TIMING -> serverWait = m.f[1] + m.f[2];
			case INTRODUCTION -> introduction(m, now);
			case GRANT -> grant(m, now);
			case REVOKE -> {
				Grant g = grants.remove(m.f[0]);
				if (g != null) revokedAt.put(g.id, now);
			}
			case GRANT_TRANSFER -> {
				Grant old = grants.remove(m.f[0]);
				if (old != null) {
					Long gen = memberships.get(m.f[2]);
					Grant g = new Grant(m.f[1], old.publisher, old.subscriber, m.f[2], gen == null ? 0 : gen);
					g.renewAt = now + config.leaseRenew;
					grants.put(g.id, g);
				}
			}
			case COVERAGE -> {
				if (m.f[0] == LmpServer.OPERATION_STREAM) {
					if (operations != null && m.f[1] != session) operations.completed(m.f[1], m.f[2]);
				} else {
					coverage(m.f[1], m.f[2], now);
				}
			}
			case RELAY -> relayed(m, now);
			case CANONICAL -> decided(m.f[2], m.f[3], m.f[4], true, now);
			case REJECT -> decided(m.f[0], m.f[1], m.f[2], false, now);
			default -> metrics.peerInvalid++;
		}
	}

	private void subscription(Msg m, long now) {
		long group = m.f[0];
		int role = (int) m.f[1];
		if (m.f[3] != Lmp.SUB_OK) {
			if (role == Lmp.ROLE_SUBSCRIBE) {
				memberships.remove(group);
				if (operations != null) operations.release(group);
				for (Grant g : grants()) if (g.subscriber == session && g.group == group) grants.remove(g.id);
			}
			return;
		}
		if (role == Lmp.ROLE_PUBLISH) {
			publishGroup = group;
			publishGeneration = m.f[2];
		} else {
			memberships.put(group, m.f[2]);
			publishers.computeIfAbsent(group, Publisher::new);
		}
	}

	private void introduction(Msg m, long now) {
		if (m.f[0] == 0 || !peers) return; // declined
		Intro i = new Intro(m.f[0], m.f[1], (int) m.f[2], (int) m.f[3], now + m.f[4] * Lmp.MS, m.f[5] != 0);
		intros.put(i.pair, i);
		Link existing = linkTo(i.partner);
		if (existing != null) {
			// One physical link per pair: measure again on it.
			existing.pair = i.pair;
			if (i.initiator) startProbe(existing, now);
			return;
		}
		if (i.initiator) host.dial(i.pair, i.ipv4, i.port);
	}

	private void grant(Msg m, long now) {
		long publisher = m.f[1], subscriber = m.f[2];
		if (publisher != session && subscriber != session) return;
		Grant g = new Grant(m.f[0], publisher, subscriber, m.f[3], m.f[5]);
		g.renewAt = now + config.leaseRenew;
		grants.put(g.id, g);
	}

	private void coverage(long publisher, long covered, long now) {
		Publisher p = publishers.get(publisher);
		if (p == null || covered <= p.coverage) return;
		for (long s = Math.max(p.coverage + 1, covered - RING + 1); s <= covered; s++) {
			int slot = (int) (s % RING);
			if (p.sequences[slot] == s && p.arrived[slot] != 0) {
				metrics.recordLead(now, now - p.arrived[slot]);
			}
		}
		p.coverage = covered;
		metrics.coverageReceived++;
	}

	// ----------------------------------------------------------------------------------------
	// Publishing.

	/** The next action sequence (starts at one); the adapter sends it upstream with the action. */
	public long nextSequence() {
		return ++sequence;
	}

	/**
	 * Sends the action element for {@code seq} (already submitted upstream by the application)
	 * as a COVERED batch, with the two previous elements for redundancy, on every outgoing route.
	 */
	public int publish(long seq, byte[] element, long now) {
		if (element.length == 0 || element.length > 127) throw new IllegalArgumentException("element size");
		if (!recent.isEmpty() && recent.get(0).length != element.length) recent.clear();
		recent.add(element);
		while (recent.size() > 3) recent.remove(0);
		if (publishGroup == 0) return 0;
		byte[] batch = new byte[recent.size() * element.length];
		for (int i = 0; i < recent.size(); i++) System.arraycopy(recent.get(i), 0, batch, i * element.length, element.length);
		Msg preview = new Msg(MsgType.PREVIEW, 0, session, LmpServer.MOVEMENT_STREAM, seq)
			.flags(Lmp.FLAG_COVERED | element.length).payload(batch);
		int sent = 0;
		for (Grant g : grants.values()) {
			if (g.publisher != session || g.group != publishGroup) continue;
			Link l = linkTo(g.subscriber);
			if (l == null) continue;
			preview.f[0] = g.id;
			if (sendPeer(l, preview)) {
				l.lastUsed = now;
				sent++;
				metrics.previewsSent++;
			}
		}
		return sent;
	}

	/** Whether operations are submitted now: the mode asks for them and the server offers them. */
	public boolean submits() {
		return operationsOffered && operations != null && (mode & Lmp.MODE_OPERATIONS) != 0;
	}

	/**
	 * Publishes one operation (spec 9.8): call right before the application sends the packet that
	 * carries it. SUBMIT marks that packet for the server; the preview goes to every granted peer
	 * that understands it. Returns the sequence, or 0 when operations are off.
	 */
	public long submit(byte[] payload, long now) {
		if (payload.length == 0 || payload.length > LmpServer.MAX_OPERATION) throw new IllegalArgumentException("operation size");
		if (!submits()) return 0;
		long seq = ++operation;
		send(new Msg(MsgType.SUBMIT, session, LmpServer.OPERATION_STREAM, seq).payload(payload));
		for (Grant g : grants.values()) {
			if (g.publisher != session || g.group != publishGroup || !operationPeers.contains(g.subscriber)) continue;
			Link l = linkTo(g.subscriber);
			if (l != null && sendPeer(l, new Msg(MsgType.PREVIEW, g.id, session, LmpServer.OPERATION_STREAM, seq).payload(payload))) {
				l.lastUsed = now;
				metrics.previewsSent++;
			}
		}
		return seq;
	}

	private void decided(long publisher, long stream, long seq, boolean accept, long now) {
		if (stream != LmpServer.OPERATION_STREAM || publisher == session || operations == null) return;
		operations.decided(publisher, seq, accept, now);
	}

	private boolean operation(Msg m, long publisher, long stream, long seq, long now) {
		if (stream != LmpServer.OPERATION_STREAM) return false;
		if (m.flags != 0 || m.payload.length == 0 || m.payload.length > LmpServer.MAX_OPERATION) metrics.peerInvalid++;
		else if (operations != null && (mode & Lmp.MODE_OPERATIONS) != 0) operations.preview(publisher, seq, m.payload, now);
		return true;
	}

	// ----------------------------------------------------------------------------------------
	// Peer links.

	/** A peer link opened (dialed by us for {@code pair}, or inbound with pair 0). */
	public void peerConnected(int link, long pair, int ipv4, int port, long now) {
		Link l = new Link(link, now);
		links.put(link, l);
		if (pair != 0) {
			Intro i = intros.get(pair);
			if (i != null) {
				l.pair = i.pair;
				l.session = i.partner;
			}
		} else {
			for (Intro i : intros.values()) {
				if (i.expires > now && i.ipv4 == ipv4 && i.port == port) {
					l.pair = i.pair;
					l.session = i.partner;
				}
			}
		}
		sendHello(l);
	}

	private void sendHello(Link l) {
		if (l.helloSent || l.pair == 0) return;
		Intro i = intros.get(l.pair);
		if (i == null) return;
		if (sendPeer(l, new Msg(MsgType.PEER_HELLO, l.pair, session, i.partner, 0))) l.helloSent = true;
	}

	public void peerClosed(int link, long now) {
		Link l = links.remove(link);
		if (l == null) return;
		if (l.probing) finishProbe(l, false, now);
	}

	/** A record from a peer link. Authority, membership and grants from a peer are never accepted. */
	public void receivePeer(int link, int channel, byte[] bytes, long now) {
		Link l = links.get(link);
		Msg m = l == null ? null : Codec.decode(bytes, channel);
		if (m == null) {
			metrics.peerInvalid++;
			return;
		}
		if (m.type == MsgType.PEER_HELLO) {
			Intro i = intros.get(m.f[0]);
			if (i == null || m.f[1] != i.partner || m.f[2] != session || (l.session != 0 && l.session != i.partner)) {
				metrics.hellosRejected++;
				return;
			}
			l.pair = i.pair;
			l.session = i.partner;
			sendHello(l);
			if (!l.ready) {
				l.ready = true;
				if (i.initiator) startProbe(l, now);
			}
			return;
		}
		if (!l.ready) {
			metrics.peerInvalid++;
			return;
		}
		l.lastUsed = now;
		switch (m.type) {
			case PROBE -> sendPeer(l, new Msg(MsgType.PROBE_REPLY, m.f[0], m.f[1], m.f[2]));
			case PROBE_REPLY -> {
				for (int k = 0; k < l.probesSent; k++) {
					if (l.nonces[k] != m.f[1] || l.sentAt[k] == 0) continue;
					if (l.replies < PROBES) l.samples[l.replies++] = now - l.sentAt[k];
					l.sentAt[k] = 0;
				}
				if (l.replies >= 2 && l.probesSent >= PROBES) finishProbe(l, true, now);
			}
			case PREVIEW -> preview(l, m, now);
			case REPORT -> {
			}
			default -> metrics.peerInvalid++;
		}
	}

	private void preview(Link l, Msg m, long now) {
		Grant g = grants.get(m.f[0]);
		long publisher = m.f[1];
		if (g == null || g.subscriber != session || g.publisher != publisher || l.session != publisher ||
			!java.util.Objects.equals(memberships.get(g.group), g.subscriberGeneration) ||
			(m.f[2] != LmpServer.OPERATION_STREAM && (m.flags & Lmp.FLAG_COVERED) == 0)) {
			Long revoked = revokedAt.get(m.f[0]);
			if (revoked == null || now - revoked > Lmp.SEC) metrics.unauthorized++;
			return;
		}
		if (operation(m, publisher, m.f[2], m.f[3], now)) {
			g.lastPreview = now;
			return;
		}
		int element = m.flags & 0x7F;
		if (element == 0 || m.payload.length % element != 0) {
			metrics.peerInvalid++;
			return;
		}
		g.lastPreview = now;
		store(publisher, m.f[3], element, m.payload, now);
	}

	/** Stores a COVERED batch of {@code publisher} once per sequence (spec 7.2). */
	private Publisher store(long publisher, long newest, int element, byte[] payload, long now) {
		Publisher p = publishers.computeIfAbsent(publisher, Publisher::new);
		int count = payload.length / element;
		for (int k = 0; k < count; k++) {
			long seq = newest - (count - 1 - k);
			if (seq <= 0) continue;
			if (seq <= p.coverage) {
				metrics.late++;
				continue;
			}
			int slot = (int) (seq % RING);
			if (p.sequences[slot] == seq) {
				metrics.duplicates++;
				continue;
			}
			p.sequences[slot] = seq;
			p.elements[slot] = Arrays.copyOfRange(payload, k * element, (k + 1) * element);
			p.arrived[slot] = now;
			if (seq > p.newest) {
				p.newest = seq;
				p.newestArrived = now;
			}
			metrics.previewsReceived++;
		}
		return p;
	}

	/** A preview the server relayed (relay mode): no grant, it came on the upstream path. */
	private void relayed(Msg m, long now) {
		int element = m.flags & 0x7F;
		long publisher = m.f[0];
		if (publisher != session && memberships.containsKey(publisher) && operation(m, publisher, m.f[1], m.f[2], now)) {
			metrics.relayedReceived++;
			return;
		}
		if ((m.flags & Lmp.FLAG_COVERED) == 0 || element == 0 || m.payload.length % element != 0 || publisher == session ||
			m.f[1] != LmpServer.MOVEMENT_STREAM) {
			metrics.peerInvalid++;
			return;
		}
		store(publisher, m.f[2], element, m.payload, now).lastRelayed = now;
		metrics.relayedReceived++;
	}

	private void startProbe(Link l, long now) {
		l.probing = true;
		l.probesSent = 0;
		l.replies = 0;
		l.nextProbe = now;
		l.probeDeadline = now + config.probeTimeout;
	}

	private void finishProbe(Link l, boolean ok, long now) {
		if (!l.probing) return;
		l.probing = false;
		if (ok) {
			long a = l.samples[0], b = l.samples[1];
			long r = (a + b) / 2;
			if (l.replies >= 3) {
				long c = l.samples[2], low = Math.min(a, b), high = Math.max(a, b);
				r = Math.max(low, Math.min(high, c));
			}
			l.rtt = r;
			metrics.probeSuccesses++;
		} else {
			metrics.probeFailures++;
		}
		send(new Msg(MsgType.PROBE_DONE, l.pair, l.session, ok ? l.rtt : 0, ok ? 1 : 0));
	}

	private void forget(long partner) {
		for (Grant g : grants()) if (g.publisher == partner || g.subscriber == partner) grants.remove(g.id);
		for (Link l : links()) {
			if (l.session == partner) {
				links.remove(l.id);
				host.hangup(l.id);
			}
		}
	}

	public void service(long now) {
		if (!welcomed()) return;
		if (operations != null) operations.service(now);
		if (now >= nextRttReport && rtt > 0) {
			send(new Msg(MsgType.RTT_REPORT, Math.min(rtt, 0xFFFF_FFFFL)));
			nextRttReport = now + Lmp.SEC;
		}
		List<Long> renew = new ArrayList<>();
		for (Grant g : grants.values()) {
			if (now >= g.renewAt) {
				renew.add(g.id);
				g.renewAt = now + config.leaseRenew;
			}
		}
		for (int i = 0; i < renew.size(); i += Lmp.MAX_LIST) {
			long[] chunk = renew.subList(i, Math.min(renew.size(), i + Lmp.MAX_LIST)).stream().mapToLong(Long::longValue).toArray();
			send(new Msg(MsgType.RENEW).list(chunk));
		}
		intros.values().removeIf(i -> i.expires + config.staleMeasurement < now);
		revokedAt.values().removeIf(t -> now - t > 5 * Lmp.SEC);
		for (Link l : links()) {
			if (l.probing) {
				if (now >= l.probeDeadline) finishProbe(l, false, now);
				else if (l.probesSent < PROBES && now >= l.nextProbe) {
					long nonce = nextNonce++;
					l.nonces[l.probesSent] = nonce;
					l.sentAt[l.probesSent] = now;
					l.probesSent++;
					l.nextProbe = now + config.probeSpacing;
					sendPeer(l, new Msg(MsgType.PROBE, l.pair, nonce, now));
				}
			}
			boolean used = l.probing;
			for (Grant g : grants.values()) used |= g.publisher == l.session || g.subscriber == l.session;
			if (!used && now - l.lastUsed > config.idleDemote) {
				links.remove(l.id);
				host.hangup(l.id);
			}
		}
	}
}
