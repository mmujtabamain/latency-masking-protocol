package com.mmujtabamain.lmpmc.natives;

import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Minimal Java 25 JNI smoke/contract test for the core-only native library (ABI v3). It loads the
 * library from {@code -Dlmp.native.path=...} and exercises creation, HELLO, advertised element
 * streams 1/3/4, interest/group memberships, peer link/hello, element publication, server
 * submission polling, digest verdicts, coverage, relay and clean shutdown.
 */
public final class NativeLmp {
	private static final int OK = 0;
	private static final int ABI_VERSION = 3;
	private static final int EVENT_META_WORDS = 12;
	private static final int SUBMISSION_META_WORDS = 5;
	private static final int CLIENT_STATE_WORDS = 39;
	private static final int SERVER_STATE_WORDS = 8;
	private static final int SERVER_METRIC_WORDS = 14;
	private static final int SESSION_WORDS = 12;
	private static final int MEMBER_WORDS = 5;
	private static final int GROUP_WORDS = 3;
	private static final int PUBLISHER_WORDS = 4;
	private static final int STREAM_WORDS = 5;
	private static final int PACKET_CEILING = 1200;

	private static final int MOVEMENT_STREAM = 1;
	private static final int BLOCK_STREAM = 3;
	private static final int STATUS_STREAM = 4;
	private static final int MOVEMENT_ELEMENT = 40;
	private static final int BLOCK_ELEMENT = 12;
	private static final int STATUS_ELEMENT = 123;
	private static final int MODE_RELAY = 1;
	private static final int MODE_PEERS = 2;
	private static final int MODE_MESH = 4;

	private static final int EV_TYPE = 0;
	private static final int EV_FLAGS = 1;
	private static final int EV_STREAM = 2;
	private static final int EV_SESSION = 3;
	private static final int EV_SEQUENCE = 4;
	private static final int EV_ELEMENT = 9;
	private static final int EV_PAYLOAD_LEN = 10;
	private static final int EV_ACCEPTED = 11;
	private static final int EVENT_PREVIEW = 0;
	private static final int EVENT_VERDICT = 1;
	private static final int EVENT_COVERAGE = 2;
	private static final int EVENT_GRANT = 4;

	private static final int CS_SESSION = 0;
	private static final int CS_WELCOMED = 2;
	private static final int CS_COVERAGE_RECEIVED = 23;
	private static final int CS_LINK_COUNT = 27;
	private static final int CS_GRANT_COUNT = 28;
	private static final int CS_PREVIEWS_LATE = 35;

	private static final int SM_SUBMISSIONS = 0;
	private static final int SM_VERDICTS = 1;
	private static final int SM_ACCEPTED = 2;
	private static final int SM_REJECTED = 3;
	private static final int SM_MISMATCHES = 4;
	private static final int SM_INVALID = 6;

	private static final int ST_STREAM = 0;
	private static final int ST_ELEMENT = 1;
	private static final int ST_PAYLOAD_BOUND = 2;
	private static final int ST_PUBLISHERS = 3;
	private static final int ST_GROUPS = 4;

	private static final int PUB_SESSION = 0;
	private static final int PUB_COVERAGE = 1;
	private static final int PUB_NEWEST = 2;
	private static final int PUB_LAST_RELAYED = 3;

	private static final int SUB_CONN = 0;
	private static final int SUB_SESSION = 1;
	private static final int SUB_PLAYER = 2;
	private static final int SUB_STREAM = 3;
	private static final int SUB_SEQUENCE = 4;

	private static final int LINK_A = 7;
	private static final int LINK_B = 8;
	private static final int PEER_IPV4 = 0x7f000001;

	static {
		String path = System.getProperty("lmp.native.path");
		if (path == null || path.isEmpty()) throw new IllegalStateException("missing -Dlmp.native.path");
		System.load(java.nio.file.Paths.get(path).toAbsolutePath().normalize().toString());
	}

	static native int abiVersion();
	static native long createClient(long[] config, int mode, int peerPort);
	static native long createServer(long[] config, long run);
	static native void destroyClient(long handle);
	static native void destroyServer(long handle);
	static native int clientStart(long handle);
	static native int clientSetRtt(long handle, long rtt, long now);
	static native int clientService(long handle, long now);
	static native int clientReceive(long handle, int conn, int channel, byte[] bytes, int length, long now);
	static native int clientPollOut(long handle, int[] meta, byte[] buffer);
	static native int clientPollEvent(long handle, long[] meta, byte[] payload);
	static native int clientPeerOpened(long handle, int link, long pair, int ipv4, int port, long now);
	static native int clientPublish(long handle, long stream, byte[] element, int length, long now, long[] outSequence);
	static native int clientPreview(long handle, long stream, long group, long sequence, byte[] element, int length, long now, int[] outSent);
	static native int clientPublisherCount(long handle, long stream);
	static native int clientPublisherInfoBySession(long handle, long stream, long session, long[] out);
	static native int clientStreams(long handle, long[] out);
	static native int clientState(long handle, long[] out);
	static native long serverConnect(long handle, int conn, int player, int ipv4, int port);
	static native int serverDisconnect(long handle, int conn, long now);
	static native int serverReceive(long handle, int conn, int channel, byte[] bytes, int length, long now);
	static native int serverInterest(long handle, int publisher, int subscriber, boolean on, long now);
	static native int serverIntroduce(long handle, int publisher, int subscriber, long group, long now, long[] outPair);
	static native int serverGrant(long handle, int publisher, int subscriber, long group, long now, long[] outGrant);
	static native int serverCoverage(long handle, int conn, long stream, long sequence);
	static native int serverRelay(long handle, int conn, long stream, long sequence, byte[] element, int length);
	static native int serverPollSubmission(long handle, long[] meta, byte[] payload);
	static native int serverVerdict(long handle, int conn, long stream, long sequence, boolean accepted, byte[] digest, int digestLength);
	static native int serverService(long handle, long now);
	static native int serverPollOut(long handle, int[] meta, byte[] buffer);
	static native int serverState(long handle, long[] out);
	static native int serverMetrics(long handle, long[] out);
	static native int serverSessions(long handle, long[] out);
	static native int serverSession(long handle, int conn, long[] out);
	static native int serverMembers(long handle, long[] out);
	static native int serverGroups(long handle, long[] out);

	private static long[] defaultConfig() {
		return new long[] {4, 4, 8, 2, 10_000_000L, 3_000_000L, 100_000L, 30_000_000L, 30_000_000L, 10_000_000L, 30_000_000L};
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}

	private static byte[] sha256(byte[] data) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(data);
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	private static boolean pumpOnce(long server, long a, long b, long now) {
		boolean progressed = false;
		int[] meta = new int[2];
		byte[] buffer = new byte[PACKET_CEILING];
		for (;;) {
			int length = serverPollOut(server, meta, buffer);
			check(length >= 0, "serverPollOut status " + length);
			if (length == 0) break;
			progressed = true;
			byte[] record = Arrays.copyOf(buffer, length);
			long target = meta[0] == 1 ? a : meta[0] == 2 ? b : 0;
			if (target != 0) {
				int status = clientReceive(target, 0, meta[1], record, length, now);
				check(status == OK, "clientReceive upstream status " + status);
			}
		}
		for (;;) {
			int length = clientPollOut(a, meta, buffer);
			check(length >= 0, "clientPollOut(a) status " + length);
			if (length == 0) break;
			progressed = true;
			byte[] record = Arrays.copyOf(buffer, length);
			int status;
			if (meta[0] == 0) {
				status = serverReceive(server, 1, meta[1], record, length, now);
			} else if (meta[0] == LINK_A) {
				status = clientReceive(b, LINK_B, meta[1], record, length, now);
			} else {
				throw new AssertionError("unexpected client a outbound conn " + meta[0]);
			}
			check(status == OK, "route(a) status " + status);
		}
		for (;;) {
			int length = clientPollOut(b, meta, buffer);
			check(length >= 0, "clientPollOut(b) status " + length);
			if (length == 0) break;
			progressed = true;
			byte[] record = Arrays.copyOf(buffer, length);
			int status;
			if (meta[0] == 0) {
				status = serverReceive(server, 2, meta[1], record, length, now);
			} else if (meta[0] == LINK_B) {
				status = clientReceive(a, LINK_A, meta[1], record, length, now);
			} else {
				throw new AssertionError("unexpected client b outbound conn " + meta[0]);
			}
			check(status == OK, "route(b) status " + status);
		}
		return progressed;
	}

	private static void pump(long server, long a, long b, long now) {
		for (int round = 0; round < 256; round++) {
			if (!pumpOnce(server, a, b, now)) return;
		}
		throw new AssertionError("pump did not settle");
	}

	private static boolean pollEvent(long client, long[] meta, byte[] payload) {
		int got = clientPollEvent(client, meta, payload);
		check(got >= 0, "clientPollEvent status " + got);
		return got == 1;
	}

	private static void expectEvent(long client, long[] meta, byte[] payload, int type, long stream,
		long sequence, int element, int payloadLength, byte[] expected) {
		check(pollEvent(client, meta, payload), "missing event type " + type + " stream " + stream);
		check(meta[EV_TYPE] == type, "event type " + meta[EV_TYPE] + " expected " + type);
		check(meta[EV_STREAM] == stream, "event stream " + meta[EV_STREAM] + " expected " + stream);
		check(meta[EV_SEQUENCE] == sequence, "event sequence " + meta[EV_SEQUENCE] + " expected " + sequence);
		check(meta[EV_ELEMENT] == element, "event element " + meta[EV_ELEMENT] + " expected " + element);
		check(meta[EV_PAYLOAD_LEN] == payloadLength,
			"event payload length " + meta[EV_PAYLOAD_LEN] + " expected " + payloadLength);
		if (expected != null) {
			check(Arrays.equals(Arrays.copyOf(payload, payloadLength), expected), "event payload mismatch");
		}
	}

	private static void expectVerdict(long client, long[] meta, byte[] payload, long stream, long sequence,
		boolean accepted, byte[] digest) {
		check(pollEvent(client, meta, payload), "missing verdict stream " + stream + " seq " + sequence);
		check(meta[EV_TYPE] == EVENT_VERDICT, "expected verdict event, got " + meta[EV_TYPE]);
		check(meta[EV_STREAM] == stream && meta[EV_SEQUENCE] == sequence, "verdict identity mismatch");
		check((meta[EV_ACCEPTED] != 0) == accepted, "verdict acceptance mismatch");
		check((meta[EV_FLAGS] & 1) == (accepted ? 1 : 0), "verdict flags mismatch");
		if (accepted) {
			check(meta[EV_PAYLOAD_LEN] == 32, "accepted verdict digest length " + meta[EV_PAYLOAD_LEN]);
			check(Arrays.equals(Arrays.copyOf(payload, 32), digest), "verdict digest mismatch");
		} else {
			check(meta[EV_PAYLOAD_LEN] == 0, "rejected verdict carried a payload");
		}
	}

	private static void pollSubmission(long server, long[] meta, byte[] payload, int conn, long session,
		int player, long stream, long sequence, byte[] expected) {
		int got = serverPollSubmission(server, meta, payload);
		check(got == 1, "missing submission status " + got);
		check(meta[SUB_CONN] == conn && meta[SUB_SESSION] == session && meta[SUB_PLAYER] == player,
			"submission identity mismatch");
		check(meta[SUB_STREAM] == stream && meta[SUB_SEQUENCE] == sequence, "submission stream/sequence mismatch");
		check(Arrays.equals(Arrays.copyOf(payload, expected.length), expected), "submission payload mismatch");
	}

	public static void main(String[] args) {
		check(abiVersion() == ABI_VERSION, "ABI version mismatch: " + abiVersion());
		long[] cfg = defaultConfig();
		long server = createServer(cfg, 7L);
		check(server != 0, "server create failed");
		long a = createClient(cfg, MODE_PEERS | MODE_MESH, 40000);
		long b = createClient(cfg, MODE_PEERS | MODE_MESH | MODE_RELAY, 40001);
		check(a != 0 && b != 0, "client create failed");
		try {
			long now = 1_000_000L;
			check(clientStart(a) == OK && clientStart(b) == OK, "client start failed");
			check(clientSetRtt(a, 40_000L, now) == OK, "set rtt failed");
			check(serverConnect(server, 1, 101, PEER_IPV4, 50001) != 0, "connect 1 failed");
			check(serverConnect(server, 2, 102, PEER_IPV4, 50002) != 0, "connect 2 failed");
			pump(server, a, b, now);

			long[] state = new long[CLIENT_STATE_WORDS];
			check(clientState(a, state) == OK, "clientState status");
			check(state[CS_WELCOMED] == 1 && state[CS_SESSION] != 0, "client a was not welcomed");
			long sessionA = state[CS_SESSION];
			check(clientState(b, state) == OK && state[CS_WELCOMED] == 1 && state[CS_SESSION] != 0,
				"client b was not welcomed");
			long sessionB = state[CS_SESSION];

			long[] session = new long[SESSION_WORDS];
			check(serverSession(server, 1, session) == 1 && session[5] == 1 && session[11] == 1,
				"server session a hello");
			check(session[2] == sessionA, "session id mismatch");
			long[] sessionBOut = new long[SESSION_WORDS];
			check(serverSession(server, 2, sessionBOut) == 1 && sessionBOut[5] == 1, "server session b hello");
			check(sessionBOut[2] == sessionB, "session b id mismatch");

			// The server advertises element streams 1, 3 and 4 with their fixed element semantics.
			long[] streams = new long[16 * STREAM_WORDS];
			int streamRows = clientStreams(a, streams);
			check(streamRows == 3, "advertised stream count " + streamRows);
			boolean seen1 = false, seen3 = false, seen4 = false;
			for (int i = 0; i < streamRows; i++) {
				int o = i * STREAM_WORDS;
				long id = streams[o + ST_STREAM];
				if (id == MOVEMENT_STREAM) {
					seen1 = true;
					check(streams[o + ST_ELEMENT] == MOVEMENT_ELEMENT, "movement element size");
					check(streams[o + ST_PAYLOAD_BOUND] == 3 * MOVEMENT_ELEMENT, "movement payload bound");
				} else if (id == BLOCK_STREAM) {
					seen3 = true;
					check(streams[o + ST_ELEMENT] == BLOCK_ELEMENT, "block element size");
					check(streams[o + ST_PAYLOAD_BOUND] == 3 * BLOCK_ELEMENT, "block payload bound");
				} else if (id == STATUS_STREAM) {
					seen4 = true;
					check(streams[o + ST_ELEMENT] == STATUS_ELEMENT, "status element size");
					check(streams[o + ST_PAYLOAD_BOUND] == 3 * STATUS_ELEMENT, "status payload bound");
				}
				check(streams[o + ST_PUBLISHERS] == 0, "fresh publisher count");
				check(streams[o + ST_GROUPS] == 0, "direct streams have no fixed groups");
			}
			check(seen1 && seen3 && seen4, "stream 1/3/4 advertisement");

			long[] outSequence = new long[1];
			int[] sentOut = new int[1];
			byte[] small = new byte[4];
			check(clientPublish(a, 2, small, small.length, now, outSequence) != OK, "stream 2 publish accepted");
			check(clientPublish(a, BLOCK_STREAM, new byte[5], 5, now, outSequence) != OK,
				"wrong block element size accepted");

			check(serverInterest(server, 1, 2, true, now) == OK, "interest failed");
			pump(server, a, b, now);
			long[] pairOut = new long[1];
			check(serverIntroduce(server, 1, 2, sessionA, now, pairOut) == OK && pairOut[0] != 0, "introduce failed");
			pump(server, a, b, now);
			long[] grantOut = new long[1];
			check(serverGrant(server, 1, 2, sessionA, now, grantOut) == OK && grantOut[0] != 0, "grant failed");
			pump(server, a, b, now);
			check(clientPeerOpened(a, LINK_A, pairOut[0], PEER_IPV4, 40001, now) == OK, "peer opened a failed");
			check(clientPeerOpened(b, LINK_B, pairOut[0], PEER_IPV4, 40000, now) == OK, "peer opened b failed");
			pump(server, a, b, now);
			check(clientState(a, state) == OK && state[CS_GRANT_COUNT] == 1, "client a grant count");
			check(clientState(b, state) == OK && state[CS_GRANT_COUNT] == 1, "client b grant count");

			long[] evMeta = new long[EVENT_META_WORDS];
			byte[] evPayload = new byte[256];
			check(pollEvent(a, evMeta, evPayload) && evMeta[EV_TYPE] == EVENT_GRANT, "client a grant event");
			check(pollEvent(b, evMeta, evPayload) && evMeta[EV_TYPE] == EVENT_GRANT, "client b grant event");
			long[] subMeta = new long[SUBMISSION_META_WORDS];
			byte[] subPayload = new byte[256];
			long[] pubInfo = new long[PUBLISHER_WORDS];

			// Stream 3: publish -> submission notification -> preview -> digest verdict -> coverage.
			byte[] block = new byte[BLOCK_ELEMENT];
			for (int i = 0; i < block.length; i++) block[i] = (byte)(i + 1);
			check(clientPublish(a, BLOCK_STREAM, block, BLOCK_ELEMENT, now, outSequence) == OK
				&& outSequence[0] == 1, "block publish failed");
			pump(server, a, b, now);
			pollSubmission(server, subMeta, subPayload, 1, sessionA, 101, BLOCK_STREAM, 1, block);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, BLOCK_STREAM, 1, BLOCK_ELEMENT, BLOCK_ELEMENT, block);
			byte[] digest = sha256(block);
			check(serverVerdict(server, 1, BLOCK_STREAM, 1, true, digest, digest.length) == OK, "verdict failed");
			check(serverCoverage(server, 1, BLOCK_STREAM, 1) == OK, "coverage failed");
			pump(server, a, b, now);
			expectVerdict(b, evMeta, evPayload, BLOCK_STREAM, 1, true, digest);
			expectEvent(b, evMeta, evPayload, EVENT_COVERAGE, BLOCK_STREAM, 1, BLOCK_ELEMENT, 0, null);
			expectVerdict(a, evMeta, evPayload, BLOCK_STREAM, 1, true, digest);
			check(clientPublisherCount(b, BLOCK_STREAM) == 1, "block publisher count");
			check(clientPublisherInfoBySession(b, BLOCK_STREAM, sessionA, pubInfo) == 1, "block publisher info");
			check(pubInfo[PUB_SESSION] == sessionA && pubInfo[PUB_COVERAGE] == 1 && pubInfo[PUB_NEWEST] == 1,
				"block publisher info values");
			check(clientState(b, state) == OK && state[CS_COVERAGE_RECEIVED] == 1, "coverage metric");

			// Mismatching and empty digests offered as accepted are relayed as rejections.
			check(clientPublish(a, BLOCK_STREAM, block, BLOCK_ELEMENT, now, outSequence) == OK
				&& outSequence[0] == 2, "block publish 2 failed");
			pump(server, a, b, now);
			pollSubmission(server, subMeta, subPayload, 1, sessionA, 101, BLOCK_STREAM, 2, block);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, BLOCK_STREAM, 2, BLOCK_ELEMENT, BLOCK_ELEMENT, block);
			byte[] wrong = digest.clone();
			wrong[0] ^= 0x55;
			check(serverVerdict(server, 1, BLOCK_STREAM, 2, true, wrong, wrong.length) == OK, "wrong verdict");
			pump(server, a, b, now);
			expectVerdict(b, evMeta, evPayload, BLOCK_STREAM, 2, false, null);
			expectVerdict(a, evMeta, evPayload, BLOCK_STREAM, 2, false, null);
			check(clientPublish(a, BLOCK_STREAM, block, BLOCK_ELEMENT, now, outSequence) == OK
				&& outSequence[0] == 3, "block publish 3 failed");
			pump(server, a, b, now);
			pollSubmission(server, subMeta, subPayload, 1, sessionA, 101, BLOCK_STREAM, 3, block);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, BLOCK_STREAM, 3, BLOCK_ELEMENT, BLOCK_ELEMENT, block);
			check(serverVerdict(server, 1, BLOCK_STREAM, 3, true, null, 0) == OK, "empty digest verdict");
			pump(server, a, b, now);
			expectVerdict(b, evMeta, evPayload, BLOCK_STREAM, 3, false, null);
			expectVerdict(a, evMeta, evPayload, BLOCK_STREAM, 3, false, null);

			// Explicit rejection and a second accepted element.
			check(clientPublish(a, BLOCK_STREAM, block, BLOCK_ELEMENT, now, outSequence) == OK
				&& outSequence[0] == 4, "block publish 4 failed");
			pump(server, a, b, now);
			pollSubmission(server, subMeta, subPayload, 1, sessionA, 101, BLOCK_STREAM, 4, block);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, BLOCK_STREAM, 4, BLOCK_ELEMENT, BLOCK_ELEMENT, block);
			check(serverVerdict(server, 1, BLOCK_STREAM, 4, false, digest, digest.length) == OK, "reject verdict");
			pump(server, a, b, now);
			expectVerdict(b, evMeta, evPayload, BLOCK_STREAM, 4, false, null);
			expectVerdict(a, evMeta, evPayload, BLOCK_STREAM, 4, false, null);
			check(clientPublish(a, BLOCK_STREAM, block, BLOCK_ELEMENT, now, outSequence) == OK
				&& outSequence[0] == 5, "block publish 5 failed");
			pump(server, a, b, now);
			pollSubmission(server, subMeta, subPayload, 1, sessionA, 101, BLOCK_STREAM, 5, block);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, BLOCK_STREAM, 5, BLOCK_ELEMENT, BLOCK_ELEMENT, block);
			check(serverVerdict(server, 1, BLOCK_STREAM, 5, true, digest, digest.length) == OK, "accept verdict 5");
			pump(server, a, b, now);
			expectVerdict(b, evMeta, evPayload, BLOCK_STREAM, 5, true, digest);
			expectVerdict(a, evMeta, evPayload, BLOCK_STREAM, 5, true, digest);

			// A preview at or below coverage is dropped by client validation.
			check(clientPreview(a, BLOCK_STREAM, sessionA, 1, block, BLOCK_ELEMENT, now, sentOut) == OK
				&& sentOut[0] == 1, "late preview send failed");
			pump(server, a, b, now);
			check(clientState(b, state) == OK && state[CS_PREVIEWS_LATE] >= 1, "late preview not counted");

			// Stream-aware relay validates elements and reaches relay-mode subscribers.
			check(serverRelay(server, 1, BLOCK_STREAM, 6, block, BLOCK_ELEMENT) == OK, "block relay failed");
			check(serverRelay(server, 1, BLOCK_STREAM, 7, block, 5) != OK, "bad relay element size accepted");
			check(serverRelay(server, 1, 2, 1, small, small.length) != OK, "stream 2 relay accepted");
			pump(server, a, b, now);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, BLOCK_STREAM, 6, BLOCK_ELEMENT, BLOCK_ELEMENT, block);
			check(clientPublisherInfoBySession(b, BLOCK_STREAM, sessionA, pubInfo) == 1
				&& pubInfo[PUB_NEWEST] == 6 && pubInfo[PUB_LAST_RELAYED] > 0, "relayed publisher info");

			// Stream 1 movement and stream 4 status elements work on the same route.
			byte[] movement = new byte[MOVEMENT_ELEMENT];
			for (int i = 0; i < movement.length; i++) movement[i] = (byte)(i + 11);
			check(clientPublish(a, MOVEMENT_STREAM, movement, MOVEMENT_ELEMENT, now, outSequence) == OK
				&& outSequence[0] == 1, "movement publish failed");
			pump(server, a, b, now);
			pollSubmission(server, subMeta, subPayload, 1, sessionA, 101, MOVEMENT_STREAM, 1, movement);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, MOVEMENT_STREAM, 1, MOVEMENT_ELEMENT, MOVEMENT_ELEMENT, movement);
			byte[] moveDigest = sha256(movement);
			check(serverVerdict(server, 1, MOVEMENT_STREAM, 1, true, moveDigest, moveDigest.length) == OK, "move verdict");
			check(serverCoverage(server, 1, MOVEMENT_STREAM, 1) == OK, "move coverage");
			pump(server, a, b, now);
			expectVerdict(b, evMeta, evPayload, MOVEMENT_STREAM, 1, true, moveDigest);
			expectEvent(b, evMeta, evPayload, EVENT_COVERAGE, MOVEMENT_STREAM, 1, MOVEMENT_ELEMENT, 0, null);
			expectVerdict(a, evMeta, evPayload, MOVEMENT_STREAM, 1, true, moveDigest);

			byte[] statusBytes = new byte[STATUS_ELEMENT];
			for (int i = 0; i < statusBytes.length; i++) statusBytes[i] = (byte)(i + 21);
			check(clientPublish(a, STATUS_STREAM, statusBytes, STATUS_ELEMENT, now, outSequence) == OK
				&& outSequence[0] == 1, "status publish failed");
			pump(server, a, b, now);
			pollSubmission(server, subMeta, subPayload, 1, sessionA, 101, STATUS_STREAM, 1, statusBytes);
			expectEvent(b, evMeta, evPayload, EVENT_PREVIEW, STATUS_STREAM, 1, STATUS_ELEMENT, STATUS_ELEMENT, statusBytes);
			check(serverVerdict(server, 1, STATUS_STREAM, 1, false, null, 0) == OK, "status reject");
			pump(server, a, b, now);
			expectVerdict(b, evMeta, evPayload, STATUS_STREAM, 1, false, null);
			expectVerdict(a, evMeta, evPayload, STATUS_STREAM, 1, false, null);

			long[] members = new long[512 * MEMBER_WORDS];
			int memberCount = serverMembers(server, members);
			check(memberCount >= 2, "membership rows " + memberCount);
			boolean publish = false, subscribe = false;
			for (int i = 0; i < memberCount; i++) {
				int o = i * MEMBER_WORDS;
				if (members[o] == sessionA && members[o + 2] == sessionA && members[o + 3] == 1) publish = true;
				if (members[o] == sessionB && members[o + 2] == sessionA && members[o + 3] == 2) subscribe = true;
			}
			check(publish && subscribe, "expected publisher own-group membership and subscriber interest");
			long[] groups = new long[256 * GROUP_WORDS];
			int groupCount = serverGroups(server, groups);
			check(groupCount >= 1, "groups missing");
			boolean group = false;
			for (int i = 0; i < groupCount; i++) {
				int o = i * GROUP_WORDS;
				if (groups[o] == sessionA && groups[o + 1] == 1 && groups[o + 2] == 1) group = true;
			}
			check(group, "publisher group membership counts");
			long[] sessions = new long[256 * SESSION_WORDS];
			check(serverSessions(server, sessions) == 2, "sessions query");
			long[] metrics = new long[SERVER_METRIC_WORDS];
			check(serverMetrics(server, metrics) == OK, "server metrics status");
			check(metrics[SM_SUBMISSIONS] == 7 && metrics[SM_VERDICTS] == 7, "submission/verdict metrics");
			check(metrics[SM_ACCEPTED] == 3 && metrics[SM_REJECTED] == 4, "accepted/rejected metrics");
			check(metrics[SM_MISMATCHES] == 2 && metrics[SM_INVALID] == 1, "mismatch/invalid metrics");

			check(serverReceive(server, 1, 3, new byte[0], 0, now) < 0, "malformed length accepted");
			check(clientStart(0) < 0, "null client handle accepted");
			check(clientService(a, now + 10_000) == OK && serverService(server, now + 10_000) == OK, "service failed");
			check(serverDisconnect(server, 1, now + 20_000) == OK, "disconnect failed");
			pump(server, a, b, now + 20_000);
		} finally {
			destroyClient(a);
			destroyClient(b);
			destroyServer(server);
		}
		System.out.println("LMP native FFI smoke test passed");
	}
}
