package com.mmujtabamain.lmpnetplay.natives;

import static org.junit.jupiter.api.Assertions.*;

import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Raw flat-ABI contract checks through the JNI bridge. */
class NativeAbiTest {
	private static void check(boolean ok, String message) {
		assertTrue(ok, message);
	}

	private static int drainTo(long server, long conn1, long conn2, long conn3, long[] clients, long now) {
		int[] meta = new int[2];
		byte[] buffer = new byte[NativeLmp.PACKET_CEILING];
		int count = 0;
		for (;;) {
			int length = NativeLmp.serverPollOut(server, meta, buffer);
			check(length >= 0, "serverPollOut status " + length);
			if (length == 0) return count;
			byte[] record = Arrays.copyOf(buffer, length);
			int conn = meta[0];
			long target = conn == conn1 ? clients[0] : conn == conn2 ? clients[1] : conn == conn3 ? clients[2] : 0;
			if (target != 0) {
				int status = NativeLmp.clientReceive(target, 0, meta[1], record, length, now);
				check(status == NativeLmp.OK, "clientReceive status " + status);
			}
			count++;
		}
	}

	private static void hello(long client, long server, int conn, long now) {
		int[] meta = new int[2];
		byte[] buffer = new byte[NativeLmp.PACKET_CEILING];
		int length = NativeLmp.clientPollOut(client, meta, buffer);
		check(length > 0 && meta[0] == NativeLmp.UPSTREAM, "client HELLO missing");
		int status = NativeLmp.serverReceive(server, conn, meta[1], Arrays.copyOf(buffer, length), length, now);
		check(status == NativeLmp.OK, "serverReceive status " + status);
	}

	@Test
	void loadsAndRunsTheFlatCoreContract() {
		NativeLmp.load();
		assertEquals(NativeLmp.ABI_VERSION, NativeLmp.abiVersion());
		long[] cfg = NativeLmp.config(new LmpConfig());
		assertEquals(0, NativeLmp.createClient(null, NativeLmp.MODE_PEERS, 0), "null config should be rejected");
		assertEquals(NativeLmp.INVALID_HANDLE, NativeLmp.clientService(0, 1), "null handle should fail cleanly");
		assertEquals(NativeLmp.INVALID_HANDLE, NativeLmp.clientReceive(0, 0, 3, new byte[0], 0, 1), "bad handle");

		long server = NativeLmp.createServer(cfg, 7L);
		long a = NativeLmp.createClient(cfg, NativeLmp.MODE_PEERS | NativeLmp.MODE_OPERATIONS, 0);
		long b = NativeLmp.createClient(cfg, NativeLmp.MODE_PEERS | NativeLmp.MODE_OPERATIONS, 0);
		check(server != 0 && a != 0 && b != 0, "create handles");
		try {
			long now = 1_000_000L;
			check(NativeLmp.clientSetMode(a, NativeLmp.MODE_PEERS | NativeLmp.MODE_OPERATIONS, 30001, now) == NativeLmp.OK, "set mode a");
			check(NativeLmp.clientSetMode(b, NativeLmp.MODE_PEERS | NativeLmp.MODE_OPERATIONS, 30002, now) == NativeLmp.OK, "set mode b");
			check(NativeLmp.clientStart(a) == NativeLmp.OK && NativeLmp.clientStart(b) == NativeLmp.OK, "start");
			check(NativeLmp.serverConnect(server, 1, 101, 0x7f000001, 50001) != 0, "connect a");
			check(NativeLmp.serverConnect(server, 2, 102, 0x7f000001, 50002) != 0, "connect b");
			hello(a, server, 1, now);
			drainTo(server, 1, 2, 0, new long[] {a, b, 0}, now);
			hello(b, server, 2, now);
			drainTo(server, 1, 2, 0, new long[] {a, b, 0}, now);
			long[] ca = new long[NativeLmp.CLIENT_STATE_WORDS];
			long[] cb = new long[NativeLmp.CLIENT_STATE_WORDS];
			check(NativeLmp.clientState(a, ca) == NativeLmp.OK && ca[NativeLmp.CS_WELCOMED] == 1, "a welcomed");
			check(NativeLmp.clientState(b, cb) == NativeLmp.OK && cb[NativeLmp.CS_WELCOMED] == 1, "b welcomed");
			long publisherSession = ca[NativeLmp.CS_SESSION];
			long subscriberSession = cb[NativeLmp.CS_SESSION];
			check(publisherSession != 0 && subscriberSession != 0 && publisherSession != subscriberSession, "sessions");
			long[] session = new long[NativeLmp.SESSION_WORDS];
			check(NativeLmp.serverSession(server, 1, session) == 1, "server session");
			check(session[NativeLmp.SES_HELLO] == 1 && session[NativeLmp.SES_OPERATIONS] == 1 && session[NativeLmp.SES_PEERS] == 1, "session flags");
			check(session[NativeLmp.SES_ID] == publisherSession, "session id");
			check(NativeLmp.serverInterest(server, 1, 2, true, now) == NativeLmp.OK, "interest");
			drainTo(server, 1, 2, 0, new long[] {a, b, 0}, now);
			long[] members = new long[512 * NativeLmp.MEMBER_WORDS];
			int memberCount = NativeLmp.serverMembers(server, members);
			check(memberCount >= 3, "membership count " + memberCount);
			boolean ownPublish = false, subscriber = false;
			for (int i = 0; i < memberCount; i++) {
				int o = i * NativeLmp.MEMBER_WORDS;
				if (members[o] == publisherSession && members[o + NativeLmp.ME_GROUP] == publisherSession && members[o + NativeLmp.ME_ROLE] == 1) ownPublish = true;
				if (members[o] == subscriberSession && members[o + NativeLmp.ME_GROUP] == publisherSession && members[o + NativeLmp.ME_ROLE] == 2) subscriber = true;
			}
			check(ownPublish && subscriber, "publisher and subscriber memberships");
			long[] groups = new long[64 * NativeLmp.GROUP_WORDS];
			int groupCount = NativeLmp.serverGroups(server, groups);
			boolean group = false;
			for (int i = 0; i < groupCount; i++) {
				int o = i * NativeLmp.GROUP_WORDS;
				if (groups[o] == publisherSession && groups[o + NativeLmp.GRP_PUBLISHERS] == 1 && groups[o + NativeLmp.GRP_SUBSCRIBERS] == 1) group = true;
			}
			check(group, "groups query");
			long[] sessions = new long[8 * NativeLmp.SESSION_WORDS];
			check(NativeLmp.serverSessions(server, sessions) == 2, "sessions count");
			long[] metrics = new long[NativeLmp.SERVER_METRIC_WORDS];
			check(NativeLmp.serverMetrics(server, metrics) == NativeLmp.OK && metrics[NativeLmp.SM_INVALID] == 0, "metrics");
			check(NativeLmp.serverReceive(server, 1, 3, new byte[0], 0, now) == NativeLmp.INVALID_ARGUMENT, "malformed receive rejected");
			check(NativeLmp.clientService(a, now + 10_000) == NativeLmp.OK && NativeLmp.clientService(b, now + 10_000) == NativeLmp.OK, "client service");
			check(NativeLmp.serverService(server, now + 10_000) == NativeLmp.OK, "server service");
			check(NativeLmp.serverDisconnect(server, 1, now + 20_000) == NativeLmp.OK, "disconnect");
			drainTo(server, 1, 2, 0, new long[] {a, b, 0}, now + 20_000);
		} finally {
			NativeLmp.destroyClient(a);
			NativeLmp.destroyClient(b);
			NativeLmp.destroyServer(server);
		}
	}
}
