package com.mmujtabamain.lmpnetplay.lmp;

import com.mmujtabamain.lmpnetplay.natives.NativeLmp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thin Java adapter around a native direct-preview server core plus the Java direct-preview
 * policy: Minecraft entity tracking supplies interest, the policy decides introductions and
 * when a measured direct path earns a grant from the subscriber's mode, caps and saving, and the
 * native core owns all wire records, memberships, grants, leases, coverage, relay and operations.
 */
public final class CoreServer implements AutoCloseable {
	public interface Sink {
		void send(int conn, int channel, byte[] record);
	}

	public static final int MOVEMENT_STREAM = NativeLmp.MOVEMENT_STREAM;
	public static final int OPERATION_STREAM = NativeLmp.OPERATION_STREAM;
	public static final int MAX_OPERATION = NativeLmp.MAX_OPERATION;
	public static final int MAX_BATCH = 3 * NativeLmp.MAX_ELEMENT;

	public static final class SessionInfo {
		public final int conn;
		public final int player;
		public final long id;
		public final int mode;
		public final int peerPort;
		public final boolean hello;
		public final boolean operations;
		public final boolean peers;
		public final long rtt;
		public final int outgoingCap;
		public final int incomingCap;
		public final int physicalCap;
		public final boolean operationsOffered;
		public final long present;

		SessionInfo(long[] r) {
			conn = (int)r[NativeLmp.SES_CONN];
			player = (int)r[NativeLmp.SES_PLAYER];
			id = r[NativeLmp.SES_ID];
			mode = (int)r[NativeLmp.SES_MODE];
			peerPort = (int)r[NativeLmp.SES_PEER_PORT];
			hello = r[NativeLmp.SES_HELLO] != 0;
			operations = r[NativeLmp.SES_OPERATIONS] != 0;
			peers = r[NativeLmp.SES_PEERS] != 0;
			rtt = r[NativeLmp.SES_RTT];
			outgoingCap = (int)r[NativeLmp.SES_OUTGOING_CAP];
			incomingCap = (int)r[NativeLmp.SES_INCOMING_CAP];
			physicalCap = (int)r[NativeLmp.SES_PHYSICAL_CAP];
			operationsOffered = r[NativeLmp.SES_OPERATIONS_OFFERED] != 0;
			present = r[NativeLmp.SES_PRESENT];
		}

		public boolean operations() {
			return operations;
		}

		public boolean peers() {
			return peers;
		}

		public long present() {
			return present;
		}
	}

	public static final class Grant {
		public final long id;
		public final int publisherConn;
		public final int subscriberConn;
		public final long group;
		public final long leaseUntil;
		public final long publisherSession;
		public final long subscriberSession;

		Grant(long[] r) {
			id = r[NativeLmp.GR_ID];
			publisherConn = (int)r[NativeLmp.GR_PUBLISHER_CONN];
			subscriberConn = (int)r[NativeLmp.GR_SUBSCRIBER_CONN];
			group = r[NativeLmp.GR_GROUP];
			leaseUntil = r[NativeLmp.GR_LEASE_UNTIL];
			publisherSession = r[NativeLmp.GR_PUBLISHER_SESSION];
			subscriberSession = r[NativeLmp.GR_SUBSCRIBER_SESSION];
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

	private static final class Measurement {
		final int a;
		final int b;
		final long rtt;
		final boolean ok;

		Measurement(int a, int b, long rtt, boolean ok) {
			this.a = a;
			this.b = b;
			this.rtt = rtt;
			this.ok = ok;
		}
	}

	public final LmpConfig config;
	private final long handle;
	private final Sink sink;
	public long serverWait;
	public long processingDelay;
	public boolean relay = true;
	public boolean paused;
	public final Metrics metrics = new Metrics();

	private long lastServerWait = Long.MIN_VALUE;
	private long lastProcessingDelay = Long.MIN_VALUE;
	private Boolean lastRelay;
	private Boolean lastPaused;
	private boolean closed;

	private final Set<Long> interested = new HashSet<>();
	private final byte[] outBuffer = new byte[NativeLmp.PACKET_CEILING];
	private final int[] outMeta = new int[2];
	private final long[] sessionBuf = new long[NativeLmp.SESSION_WORDS];
	private final long[] sessionsBuf = new long[256 * NativeLmp.SESSION_WORDS];
	private final long[] measurementBuf = new long[256 * NativeLmp.MEASUREMENT_WORDS];
	private final long[] grantBuf = new long[1024 * NativeLmp.GRANT_WORDS];
	private final long[] metricsBuf = new long[NativeLmp.SERVER_METRIC_WORDS];
	private final long[] stateBuf = new long[NativeLmp.SERVER_STATE_WORDS];
	private final long[] out = new long[1];

	public CoreServer(LmpConfig config, long run, Sink sink) {
		this.config = config;
		this.sink = sink;
		NativeLmp.load();
		long created = NativeLmp.createServer(NativeLmp.config(config), run);
		if (created == 0) throw new IllegalStateException("Could not create the native LMP server core");
		this.handle = created;
		syncSettings();
	}

	private static long pairKey(int publisher, int subscriber) {
		return ((long)publisher << 32) | (subscriber & 0xFFFF_FFFFL);
	}

	private static long unorderedKey(int a, int b) {
		return a <= b ? pairKey(a, b) : pairKey(b, a);
	}

	private static long nowMicros() {
		return System.nanoTime() / 1_000L;
	}

	private void syncSettings() {
		if (closed || handle == 0) return;
		if (serverWait != lastServerWait || processingDelay != lastProcessingDelay) {
			NativeLmp.serverSetTiming(handle, serverWait, processingDelay);
			lastServerWait = serverWait;
			lastProcessingDelay = processingDelay;
		}
		if (lastRelay == null || lastRelay != relay) {
			NativeLmp.serverSetRelay(handle, relay);
			lastRelay = relay;
		}
		if (lastPaused == null || lastPaused != paused) {
			NativeLmp.serverSetPaused(handle, paused);
			lastPaused = paused;
		}
	}

	private void refreshMetrics() {
		if (closed || handle == 0) return;
		if (NativeLmp.serverMetrics(handle, metricsBuf) != NativeLmp.OK) return;
		metrics.invalid = metricsBuf[NativeLmp.SM_INVALID];
		metrics.introductions = metricsBuf[NativeLmp.SM_INTRODUCTIONS];
		metrics.grants = metricsBuf[NativeLmp.SM_GRANTS];
		metrics.revocations = metricsBuf[NativeLmp.SM_REVOCATIONS];
		metrics.declined = metricsBuf[NativeLmp.SM_DECLINED];
		metrics.coverage = metricsBuf[NativeLmp.SM_COVERAGE];
		metrics.relayed = metricsBuf[NativeLmp.SM_RELAYED];
		metrics.accepted = metricsBuf[NativeLmp.SM_ACCEPTED];
		metrics.rejected = metricsBuf[NativeLmp.SM_REJECTED];
	}

	private void drain() {
		if (closed || handle == 0) return;
		for (;;) {
			int length = NativeLmp.serverPollOut(handle, outMeta, outBuffer);
			if (length == 0) break;
			if (length < 0) throw new IllegalStateException("native server outbox poll failed: " + length);
			sink.send(outMeta[0], outMeta[1], Arrays.copyOf(outBuffer, length));
		}
		refreshMetrics();
	}

	public long connect(int conn, int player, int ipv4, int port) {
		if (closed || handle == 0) return 0;
		syncSettings();
		long session = NativeLmp.serverConnect(handle, conn, player, ipv4, port);
		drain();
		return session;
	}

	public void disconnect(int conn) {
		if (closed || handle == 0) return;
		interested.removeIf(key -> (int)(key >> 32) == conn || (int)(long)key == conn);
		NativeLmp.serverDisconnect(handle, conn, nowMicros());
		drain();
	}

	public void receive(int conn, int channel, byte[] bytes, long now) {
		if (closed || handle == 0) return;
		syncSettings();
		NativeLmp.serverReceive(handle, conn, channel, bytes, bytes.length, now);
		considerAll(now);
		drain();
	}

	public void interest(int publisherConn, int subscriberConn, boolean on, long now) {
		if (closed || handle == 0 || publisherConn == subscriberConn) return;
		syncSettings();
		int status = NativeLmp.serverInterest(handle, publisherConn, subscriberConn, on, now);
		if (status == NativeLmp.NOT_FOUND) return;
		long key = pairKey(publisherConn, subscriberConn);
		if (on) interested.add(key);
		else interested.remove(key);
		if (on) considerAll(now);
		drain();
	}

	public void service(long now) {
		if (closed || handle == 0) return;
		syncSettings();
		NativeLmp.serverService(handle, now);
		if (!paused) considerAll(now);
		drain();
	}

	private void considerAll(long now) {
		if (paused || interested.isEmpty() || closed || handle == 0) return;
		int sessionCount = NativeLmp.serverSessions(handle, sessionsBuf);
		if (sessionCount <= 0) return;
		Map<Integer, SessionInfo> sessions = new HashMap<>(sessionCount * 2);
		for (int i = 0; i < sessionCount; i++) {
			int o = i * NativeLmp.SESSION_WORDS;
			long[] row = new long[NativeLmp.SESSION_WORDS];
			System.arraycopy(sessionsBuf, o, row, 0, NativeLmp.SESSION_WORDS);
			SessionInfo info = new SessionInfo(row);
			sessions.put(info.conn, info);
		}
		int measurementCount = NativeLmp.serverMeasurements(handle, measurementBuf);
		Map<Long, Measurement> measurements = new HashMap<>(Math.max(0, measurementCount) * 2);
		if (measurementCount > 0) {
			for (int i = 0; i < measurementCount; i++) {
				int o = i * NativeLmp.MEASUREMENT_WORDS;
				int a = (int)measurementBuf[o + NativeLmp.MS_A_CONN];
				int b = (int)measurementBuf[o + NativeLmp.MS_B_CONN];
				measurements.put(unorderedKey(a, b), new Measurement(a, b,
					measurementBuf[o + NativeLmp.MS_RTT], measurementBuf[o + NativeLmp.MS_OK] != 0));
			}
		}
		for (long key : interested) {
			int publisher = (int)(key >> 32);
			int subscriber = (int)(long)key;
			SessionInfo p = sessions.get(publisher);
			SessionInfo s = sessions.get(subscriber);
			if (p == null || s == null || !p.hello || !s.hello || !p.peers() || !s.peers()) continue;
			// Keep the native membership in sync once both endpoints have said HELLO.
			NativeLmp.serverInterest(handle, publisher, subscriber, true, now);
			Measurement measured = measurements.get(unorderedKey(publisher, subscriber));
			if (measured != null) {
				if (measured.ok) maybeGrant(p, s, measured.rtt, now);
				continue;
			}
			NativeLmp.serverIntroduce(handle, publisher, subscriber, p.id, now, out);
		}
	}

	private void maybeGrant(SessionInfo p, SessionInfo s, long directRtt, long now) {
		if (paused) return;
		int grantCount = NativeLmp.serverGrants(handle, grantBuf);
		if (grantCount < 0) return;
		int outCount = 0;
		int inCount = 0;
		for (int i = 0; i < grantCount; i++) {
			int o = i * NativeLmp.GRANT_WORDS;
			if (grantBuf[o + NativeLmp.GR_PUBLISHER_CONN] == p.conn &&
				grantBuf[o + NativeLmp.GR_SUBSCRIBER_CONN] == s.conn) return;
			if (grantBuf[o + NativeLmp.GR_PUBLISHER_CONN] == p.conn) outCount++;
			if (grantBuf[o + NativeLmp.GR_SUBSCRIBER_CONN] == s.conn) inCount++;
		}
		if (!interested.contains(pairKey(p.conn, s.conn))) return;
		boolean mesh = (s.mode & Lmp.MODE_MESH) != 0;
		boolean random = (s.mode & Lmp.MODE_RANDOM) != 0;
		long saving = p.rtt / 2 + serverWait + processingDelay + s.rtt / 2 - directRtt / 2;
		if (!mesh && !random && saving < config.enterSaving) return;
		if (!mesh) {
			int outCap = Math.min(p.outgoingCap, config.outgoingCap);
			int inCap = Math.min(s.incomingCap, config.incomingCap);
			if (outCount >= outCap || inCount >= inCap) return;
		}
		NativeLmp.serverGrant(handle, p.conn, s.conn, p.id, now, out);
	}

	public void advertiseTiming() {
		if (closed || handle == 0) return;
		syncSettings();
		NativeLmp.serverAdvertiseTiming(handle);
		drain();
	}

	public void relay(int conn, long sequence, byte[] element) {
		if (closed || handle == 0 || element == null) return;
		syncSettings();
		if (element.length == 0 || element.length > NativeLmp.MAX_ELEMENT) return;
		NativeLmp.serverRelay(handle, conn, sequence, element, element.length);
		drain();
	}

	public void coverage(int conn, long sequence) {
		if (closed || handle == 0 || sequence <= 0) return;
		syncSettings();
		NativeLmp.serverCoverage(handle, conn, sequence);
		drain();
	}

	public long open(int conn, int kind) {
		if (closed || handle == 0) return 0;
		int status = NativeLmp.serverOpen(handle, conn, kind, out);
		return status == NativeLmp.OK ? out[0] : 0;
	}

	public void decide(int conn, long operation, boolean accept) {
		if (closed || handle == 0 || operation <= 0) return;
		NativeLmp.serverDecide(handle, conn, operation, accept);
		drain();
	}

	public void complete(int conn, long operation) {
		if (closed || handle == 0 || operation <= 0) return;
		NativeLmp.serverComplete(handle, conn, operation);
		drain();
	}

	public SessionInfo session(int conn) {
		if (closed || handle == 0) return null;
		if (NativeLmp.serverSession(handle, conn, sessionBuf) != 1) return null;
		return new SessionInfo(sessionBuf);
	}

	public List<Grant> grants() {
		if (closed || handle == 0) return List.of();
		int count = NativeLmp.serverGrants(handle, grantBuf);
		if (count <= 0) return List.of();
		List<Grant> outList = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int o = i * NativeLmp.GRANT_WORDS;
			long[] row = new long[NativeLmp.GRANT_WORDS];
			System.arraycopy(grantBuf, o, row, 0, NativeLmp.GRANT_WORDS);
			outList.add(new Grant(row));
		}
		return outList;
	}

	@Override
	public void close() {
		if (closed) return;
		closed = true;
		interested.clear();
		NativeLmp.destroyServer(handle);
	}
}
