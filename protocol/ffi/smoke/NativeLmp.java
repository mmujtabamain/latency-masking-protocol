package com.mmujtabamain.lmpnetplay.natives;

/**
 * Minimal Java 25 JNI smoke/contract test for the core-only native library. It loads the library
 * from {@code -Dlmp.native.path=...} and exercises creation, HELLO, interest/group memberships,
 * queries, outbox polling and clean shutdown.
 */
public final class NativeLmp {
	private static final int OK = 0;
	private static final int EVENT_META_WORDS = 11;
	private static final int CLIENT_STATE_WORDS = 50;
	private static final int SERVER_STATE_WORDS = 8;
	private static final int SERVER_METRIC_WORDS = 14;
	private static final int SESSION_WORDS = 14;
	private static final int MEMBER_WORDS = 5;
	private static final int GROUP_WORDS = 3;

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
	static native int clientState(long handle, long[] out);
	static native long serverConnect(long handle, int conn, int player, int ipv4, int port);
	static native int serverDisconnect(long handle, int conn, long now);
	static native int serverReceive(long handle, int conn, int channel, byte[] bytes, int length, long now);
	static native int serverInterest(long handle, int publisher, int subscriber, boolean on, long now);
	static native int serverService(long handle, long now);
	static native int serverPollOut(long handle, int[] meta, byte[] buffer);
	static native int serverState(long handle, long[] out);
	static native int serverMetrics(long handle, long[] out);
	static native int serverSessions(long handle, long[] out);
	static native int serverSession(long handle, int conn, long[] out);
	static native int serverMembers(long handle, long[] out);
	static native int serverGroups(long handle, long[] out);

	private static long[] defaultConfig() {
		return new long[] {4, 4, 8, 2, 10_000_000L, 3_000_000L, 100_000L, 30_000_000L, 30_000_000L, 10_000_000L, 30_000_000L, 1_000_000L, 5_000_000L};
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}

	private static int drainServer(long server, long client1, long client2, long now) {
		int count = 0;
		int[] meta = new int[2];
		byte[] buffer = new byte[1200];
		for (;;) {
			int length = serverPollOut(server, meta, buffer);
			check(length >= 0, "serverPollOut status " + length);
			if (length == 0) return count;
			byte[] record = java.util.Arrays.copyOf(buffer, length);
			int conn = meta[0];
			long target = conn == 1 ? client1 : conn == 2 ? client2 : 0;
			if (target != 0) {
				int status = clientReceive(target, 0, meta[1], record, length, now);
				check(status == OK, "clientReceive status " + status);
			}
			count++;
		}
	}

	private static void sendHello(long client, long server, int conn, long now) {
		int[] meta = new int[2];
		byte[] buffer = new byte[1200];
		int length = clientPollOut(client, meta, buffer);
		check(length > 0 && meta[0] == 0, "client hello missing");
		byte[] record = java.util.Arrays.copyOf(buffer, length);
		int status = serverReceive(server, conn, meta[1], record, length, now);
		check(status == OK, "serverReceive status " + status);
	}

	public static void main(String[] args) {
		check(abiVersion() == 1, "ABI version mismatch");
		long[] cfg = defaultConfig();
		long server = createServer(cfg, 7L);
		check(server != 0, "server create failed");
		long a = createClient(cfg, 2 | 16, 40000);
		long b = createClient(cfg, 2 | 16, 40001);
		check(a != 0 && b != 0, "client create failed");
		try {
			long now = 1_000_000L;
			check(clientStart(a) == OK && clientStart(b) == OK, "client start failed");
			check(clientSetRtt(a, 40_000L, now) == OK, "set rtt failed");
			check(serverConnect(server, 1, 101, 0x7f000001, 50001) != 0, "connect 1 failed");
			check(serverConnect(server, 2, 102, 0x7f000001, 50002) != 0, "connect 2 failed");
			sendHello(a, server, 1, now);
			drainServer(server, a, b, now);
			sendHello(b, server, 2, now);
			drainServer(server, a, b, now);

			long[] state = new long[CLIENT_STATE_WORDS];
			check(clientState(a, state) == OK, "clientState status");
			check(state[2] == 1 && state[0] != 0, "client was not welcomed");
			long[] session = new long[SESSION_WORDS];
			check(serverSession(server, 1, session) == 1 && session[5] == 1 && session[6] == 1,
				"server session hello/operations flags");
			check(session[2] != 0 && session[2] == state[0], "session id mismatch");
			long publisherSession = session[2];
			long[] sessionB = new long[SESSION_WORDS];
			check(serverSession(server, 2, sessionB) == 1 && sessionB[5] == 1, "second session hello");
			long subscriberSession = sessionB[2];

			check(serverInterest(server, 1, 2, true, now) == OK, "interest failed");
			drainServer(server, a, b, now);
			long[] members = new long[512 * MEMBER_WORDS];
			int memberCount = serverMembers(server, members);
			check(memberCount >= 2, "membership rows " + memberCount);
			boolean publish = false, subscribe = false;
			for (int i = 0; i < memberCount; i++) {
				int o = i * MEMBER_WORDS;
				if (members[o] == publisherSession && members[o + 2] == publisherSession && members[o + 3] == 1) publish = true;
				if (members[o] == subscriberSession && members[o + 2] == publisherSession && members[o + 3] == 2) subscribe = true;
			}
			check(publish && subscribe, "expected publisher own-group membership and subscriber interest");
			long[] groups = new long[256 * GROUP_WORDS];
			int groupCount = serverGroups(server, groups);
			check(groupCount >= 1, "groups missing");
			boolean group = false;
			for (int i = 0; i < groupCount; i++) {
				int o = i * GROUP_WORDS;
				if (groups[o] == publisherSession && groups[o + 1] == 1 && groups[o + 2] == 1) group = true;
			}
			check(group, "publisher group membership counts");
			long[] sessions = new long[256 * SESSION_WORDS];
			check(serverSessions(server, sessions) == 2, "sessions query");
			long[] metrics = new long[SERVER_METRIC_WORDS];
			check(serverMetrics(server, metrics) == OK && metrics[6] == 0, "server metrics");

			check(serverReceive(server, 1, 3, new byte[0], 0, now) < 0, "malformed length accepted");
			check(clientStart(0) < 0, "null client handle accepted");
			check(clientService(a, now + 10_000) == OK && serverService(server, now + 10_000) == OK, "service failed");
			check(serverDisconnect(server, 1, now + 20_000) == OK, "disconnect failed");
			drainServer(server, a, b, now + 20_000);
		} finally {
			destroyClient(a);
			destroyClient(b);
			destroyServer(server);
		}
		System.out.println("LMP native FFI smoke test passed");
	}
}
