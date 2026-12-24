package com.mmujtabamain.lmpnetplay.lmp;

import com.mmujtabamain.lmpnetplay.natives.NativeLmp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Thin Java adapter around a native direct-preview client core. It owns no protocol logic: wire
 * records, links, probes, grants, covered previews, operations settlement and expiry, coverage
 * and metrics all live in C3. It drains the core's outbox to the transport, dispatches operations
 * events to the application, and exposes state as render-facing snapshots.
 */
public final class CoreClient implements AutoCloseable {
	public interface Host {
		void sendUpstream(int channel, byte[] record);

		boolean sendPeer(int link, int channel, byte[] record);

		void dial(long pair, int ipv4, int port);

		void hangup(int link);
	}

	public enum OperationOutcome {
		ACCEPTED, REJECTED, EXPIRED
	}

	public interface OperationsHandler {
		void preview(long publisher, long sequence, byte[] payload);

		void settle(long publisher, long sequence, OperationOutcome outcome);

		void complete(long publisher, long sequence);
	}

	public static final int MAX_BATCH = 3 * NativeLmp.MAX_ELEMENT;
	public static final int MAX_OPERATION = NativeLmp.MAX_OPERATION;

	/** A render-facing snapshot of one publisher's COVERED state. */
	public final class Publisher {
		public final long session;
		public final long coverage;
		public final long newest;
		public final long lastRelayed;

		Publisher(long session, long coverage, long newest, long lastRelayed) {
			this.session = session;
			this.coverage = coverage;
			this.newest = newest;
			this.lastRelayed = lastRelayed;
		}

		public byte[] elementAt(long sequence) {
			return publisherElement(session, sequence);
		}

		public byte[] latest(long now, long expiry) {
			return publisherLatest(session, now);
		}
	}

	public static final class Grant {
		public final long id;
		public final long publisher;
		public final long subscriber;
		public final long group;
		public final long leaseUntil;
		public final long lastPreview;

		Grant(long id, long publisher, long subscriber, long group, long leaseUntil, long lastPreview) {
			this.id = id;
			this.publisher = publisher;
			this.subscriber = subscriber;
			this.group = group;
			this.leaseUntil = leaseUntil;
			this.lastPreview = lastPreview;
		}
	}

	public static final class Link {
		public final int id;
		public final long session;
		public final long pair;
		public final boolean ready;
		public final boolean outbound;
		public final long rtt;
		public final long lastUsed;

		Link(int id, long session, long pair, boolean ready, boolean outbound, long rtt, long lastUsed) {
			this.id = id;
			this.session = session;
			this.pair = pair;
			this.ready = ready;
			this.outbound = outbound;
			this.rtt = rtt;
			this.lastUsed = lastUsed;
		}
	}

	/** Read-mostly counters refreshed from the native client state. */
	public final class Metrics {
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
		public long leadSum;
		public long leadCount;

		private Metrics() {}

		public long recentLead(long now) {
			return handle == 0 ? -1 : NativeLmp.clientRecentLead(handle, now);
		}
	}

	public final LmpConfig config;
	private final Host host;
	private final long handle;
	private long mode;
	private int peerPort;
	private OperationsHandler operationsHandler;
	private long sequence;

	public long session;
	public int player;
	public volatile long rtt;
	public boolean welcomed;
	public final Metrics metrics = new Metrics();

	private final long[] stateBuffer = new long[NativeLmp.CLIENT_STATE_WORDS];
	private final int[] outMeta = new int[2];
	private final byte[] outBuffer = new byte[NativeLmp.PACKET_CEILING];
	private final long[] eventMeta = new long[NativeLmp.EVENT_META_WORDS];
	private final byte[] eventPayload = new byte[256];
	private final long[] dialOut = new long[4];
	private final long[] sequenceOut = new long[1];
	private final int[] intOut = new int[1];
	private boolean draining;
	private boolean closed;

	public CoreClient(LmpConfig config, Host host, int mode) {
		this.config = config;
		this.host = host;
		NativeLmp.load();
		long created = NativeLmp.createClient(NativeLmp.config(config), mode, 0);
		if (created == 0) throw new IllegalStateException("Could not create the native LMP client core");
		this.handle = created;
		this.mode = mode;
	}

	public CoreClient(LmpConfig config, Host host, boolean peers) {
		this(config, host, peers ? Lmp.MODE_PEERS : 0);
	}

	public OperationsHandler operations(OperationsHandler handler) {
		this.operationsHandler = handler;
		return handler;
	}

	/** Introduces this client on the upstream connection. */
	public void hello(int peerPort) {
		if (closed || handle == 0) return;
		this.peerPort = peerPort;
		int effective = effectiveMode();
		NativeLmp.clientSetMode(handle, effective, peerPort, nowMicros());
		NativeLmp.clientStart(handle);
		drain();
	}

	private int effectiveMode() {
		int bits = (int)mode;
		if (operationsHandler == null) bits &= ~Lmp.MODE_OPERATIONS;
		return bits;
	}

	public int mode() {
		return (int)mode;
	}

	public boolean peers() {
		return (mode & Lmp.MODE_PEERS) != 0 && peerPort != 0;
	}

	public boolean welcomed() {
		return welcomed;
	}

	public void setMode(int bits, int port) {
		if (closed || handle == 0) return;
		mode = bits;
		if (port != 0) peerPort = port;
		NativeLmp.clientSetMode(handle, effectiveMode(), peerPort, nowMicros());
		drain();
	}

	public long nextSequence() {
		return ++sequence;
	}

	public long submit(byte[] payload, long now) {
		if (closed || handle == 0) return 0;
		if (payload.length == 0 || payload.length > MAX_OPERATION) throw new IllegalArgumentException("operation size");
		int status = NativeLmp.clientSubmitOperation(handle, payload, payload.length, now, sequenceOut);
		drain();
		return status == NativeLmp.OK ? sequenceOut[0] : 0;
	}

	public int publish(long seq, byte[] element, long now) {
		if (closed || handle == 0) return 0;
		if (element.length == 0 || element.length > NativeLmp.MAX_ELEMENT) throw new IllegalArgumentException("element size");
		int status = NativeLmp.clientPublishCovered(handle, NativeLmp.MOVEMENT_STREAM, seq, element, element.length, now, intOut);
		drain();
		return status == NativeLmp.OK ? intOut[0] : 0;
	}

	public void receiveUpstream(int channel, byte[] bytes, long now) {
		if (closed || handle == 0) return;
		NativeLmp.clientReceive(handle, NativeLmp.UPSTREAM, channel, bytes, bytes.length, now);
		drain();
	}

	public void receivePeer(int link, int channel, byte[] bytes, long now) {
		if (closed || handle == 0) return;
		NativeLmp.clientReceive(handle, link, channel, bytes, bytes.length, now);
		drain();
	}

	public void peerConnected(int link, long pair, int ipv4, int port, long now) {
		if (closed || handle == 0) return;
		NativeLmp.clientPeerOpened(handle, link, pair, ipv4, port, now);
		drain();
	}

	public void peerClosed(int link, long now) {
		if (closed || handle == 0) return;
		NativeLmp.clientPeerClosed(handle, link, now);
		drain();
	}

	public void service(long now) {
		if (closed || handle == 0) return;
		if (rtt > 0) NativeLmp.clientSetRtt(handle, rtt, now);
		NativeLmp.clientService(handle, now);
		drain();
	}

	private static long nowMicros() {
		return System.nanoTime() / 1_000L;
	}

	private void drain() {
		if (draining || closed || handle == 0) return;
		draining = true;
		try {
			for (int guard = 0; guard < 1024; guard++) {
				boolean more = false;
				for (;;) {
					int length = NativeLmp.clientPollOut(handle, outMeta, outBuffer);
					if (length == 0) break;
					if (length < 0) throw new IllegalStateException("native client outbox poll failed: " + length);
					byte[] record = Arrays.copyOf(outBuffer, length);
					int conn = outMeta[0];
					int channel = outMeta[1];
					if (conn == NativeLmp.UPSTREAM) host.sendUpstream(channel, record);
					else host.sendPeer(conn, channel, record);
					more = true;
				}
				for (;;) {
					int got = NativeLmp.clientNextDial(handle, dialOut);
					if (got == 0) break;
					if (got < 0) throw new IllegalStateException("native client dial poll failed: " + got);
					host.dial(dialOut[0], (int)dialOut[1], (int)dialOut[2]);
					more = true;
				}
				for (;;) {
					int link = NativeLmp.clientNextHangup(handle);
					if (link == 0) break;
					if (link < 0) throw new IllegalStateException("native client hangup poll failed: " + link);
					host.hangup(link);
					more = true;
				}
				for (;;) {
					int got = NativeLmp.clientPollEvent(handle, eventMeta, eventPayload);
					if (got == 0) break;
					if (got < 0) throw new IllegalStateException("native client event poll failed: " + got);
					dispatchEvent((int)eventMeta[NativeLmp.EV_PAYLOAD_LEN]);
					more = true;
				}
				if (!more) break;
			}
			refresh();
		} finally {
			draining = false;
		}
	}

	private void dispatchEvent(int length) {
		int type = (int)eventMeta[NativeLmp.EV_TYPE];
		long stream = eventMeta[NativeLmp.EV_STREAM];
		long publisher = eventMeta[NativeLmp.EV_SESSION];
		long seq = eventMeta[NativeLmp.EV_SEQUENCE];
		int outcome = (int)eventMeta[NativeLmp.EV_OUTCOME];
		if (stream != NativeLmp.OPERATION_STREAM || operationsHandler == null) return;
		switch (type) {
			case NativeLmp.EVENT_PREVIEW -> operationsHandler.preview(publisher, seq,
				Arrays.copyOf(eventPayload, Math.min(length, eventPayload.length)));
			case NativeLmp.EVENT_DELIVER -> operationsHandler.settle(publisher, seq,
				outcome == Lmp.OUTCOME_ACCEPTED || outcome == Lmp.OUTCOME_TRANSFORMED
					? OperationOutcome.ACCEPTED : OperationOutcome.REJECTED);
			case NativeLmp.EVENT_REJECT -> operationsHandler.settle(publisher, seq, OperationOutcome.REJECTED);
			case NativeLmp.EVENT_EXPIRE -> operationsHandler.settle(publisher, seq, OperationOutcome.EXPIRED);
			case NativeLmp.EVENT_CHECKPOINT -> operationsHandler.complete(publisher, seq);
			default -> {
			}
		}
	}

	private void refresh() {
		if (handle == 0 || closed) return;
		int status = NativeLmp.clientState(handle, stateBuffer);
		if (status != NativeLmp.OK) return;
		session = stateBuffer[NativeLmp.CS_SESSION];
		player = (int)stateBuffer[NativeLmp.CS_PLAYER];
		welcomed = stateBuffer[NativeLmp.CS_WELCOMED] != 0;
		metrics.previewsSent = stateBuffer[NativeLmp.CS_PREVIEWS_SENT];
		metrics.previewsReceived = stateBuffer[NativeLmp.CS_PREVIEWS_RECEIVED];
		metrics.duplicates = stateBuffer[NativeLmp.CS_COVERED_DUPLICATES];
		metrics.late = stateBuffer[NativeLmp.CS_COVERED_LATE];
		metrics.unauthorized = stateBuffer[NativeLmp.CS_UNAUTHORIZED_PREVIEWS];
		metrics.peerInvalid = stateBuffer[NativeLmp.CS_PEER_INVALID];
		metrics.hellosRejected = stateBuffer[NativeLmp.CS_HELLOS_REJECTED];
		metrics.probeSuccesses = stateBuffer[NativeLmp.CS_PROBE_SUCCESSES];
		metrics.probeFailures = stateBuffer[NativeLmp.CS_PROBE_FAILURES];
		metrics.coverageReceived = stateBuffer[NativeLmp.CS_COVERAGE_RECEIVED];
		metrics.relayedReceived = stateBuffer[NativeLmp.CS_RELAYED_RECEIVED];
		metrics.leadSum = stateBuffer[NativeLmp.CS_LEAD_SUM];
		metrics.leadCount = stateBuffer[NativeLmp.CS_LEAD_COUNT];
	}

	public int operationsPending() {
		if (handle == 0 || closed) return 0;
		NativeLmp.clientState(handle, stateBuffer);
		return (int)stateBuffer[NativeLmp.CS_OPERATIONS_PENDING];
	}

	public Integer playerOf(long session) {
		if (handle == 0 || closed) return null;
		int value = NativeLmp.clientPlayerOf(handle, session);
		return value <= 0 ? null : value;
	}

	public Long sessionOf(int player) {
		if (handle == 0 || closed) return null;
		long value = NativeLmp.clientSessionOf(handle, player);
		return value == 0 ? null : value;
	}

	public List<Publisher> publishers() {
		if (handle == 0 || closed) return List.of();
		int count = NativeLmp.clientPublisherCount(handle);
		if (count <= 0) return List.of();
		List<Publisher> out = new ArrayList<>(count);
		long[] info = new long[NativeLmp.PUBLISHER_WORDS];
		for (int i = 0; i < count; i++) {
			if (NativeLmp.clientPublisherInfo(handle, i, info) != 1) continue;
			out.add(new Publisher(info[NativeLmp.PUB_SESSION], info[NativeLmp.PUB_COVERAGE],
				info[NativeLmp.PUB_NEWEST], info[NativeLmp.PUB_LAST_RELAYED]));
		}
		return out;
	}

	public Publisher publisher(long session) {
		if (handle == 0 || closed) return null;
		long[] info = new long[NativeLmp.PUBLISHER_WORDS];
		if (NativeLmp.clientPublisherInfoBySession(handle, session, info) != 1) return null;
		return new Publisher(info[NativeLmp.PUB_SESSION], info[NativeLmp.PUB_COVERAGE],
			info[NativeLmp.PUB_NEWEST], info[NativeLmp.PUB_LAST_RELAYED]);
	}

	private byte[] publisherLatest(long session, long now) {
		if (handle == 0 || closed) return null;
		byte[] buffer = new byte[NativeLmp.MAX_ELEMENT];
		int status = NativeLmp.clientPublisherLatest(handle, session, now, buffer, sequenceOut, intOut);
		if (status != 1) return null;
		return Arrays.copyOf(buffer, intOut[0]);
	}

	private byte[] publisherElement(long session, long sequence) {
		if (handle == 0 || closed || sequence <= 0) return null;
		byte[] buffer = new byte[NativeLmp.MAX_ELEMENT];
		int status = NativeLmp.clientPublisherElement(handle, session, sequence, buffer, intOut);
		if (status != 1) return null;
		return Arrays.copyOf(buffer, intOut[0]);
	}

	public List<Grant> grants() {
		if (handle == 0 || closed) return List.of();
		long[] rows = new long[128 * NativeLmp.CLIENT_GRANT_WORDS];
		int count = NativeLmp.clientGrants(handle, rows);
		if (count <= 0) return List.of();
		List<Grant> out = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int o = i * NativeLmp.CLIENT_GRANT_WORDS;
			out.add(new Grant(rows[o], rows[o + 1], rows[o + 2], rows[o + 3], rows[o + 4], rows[o + 5]));
		}
		return out;
	}

	public List<Link> links() {
		if (handle == 0 || closed) return List.of();
		long[] rows = new long[40 * NativeLmp.CLIENT_LINK_WORDS];
		int count = NativeLmp.clientLinks(handle, rows);
		if (count <= 0) return List.of();
		List<Link> out = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int o = i * NativeLmp.CLIENT_LINK_WORDS;
			out.add(new Link((int)rows[o], rows[o + 1], rows[o + 2], rows[o + 3] != 0, rows[o + 4] != 0, rows[o + 5], rows[o + 6]));
		}
		return out;
	}

	public boolean direct(long publisher, long now, long window) {
		for (Grant g : grants()) {
			if (g.publisher == publisher && g.subscriber == session && g.lastPreview != 0 && now - g.lastPreview <= window) return true;
		}
		return false;
	}

	public boolean relayed(long publisher, long now, long window) {
		Publisher p = publisher(publisher);
		return p != null && p.lastRelayed != 0 && now - p.lastRelayed <= window;
	}

	public void close() {
		if (closed) return;
		closed = true;
		NativeLmp.destroyClient(handle);
	}
}
