package com.mmujtabamain.lmpnetplay.lmp;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The rewritten direct-preview client/server adapters over the native C3 core: HELLO, interest,
 * introduction/probe measurement, policy grant, covered previews and coverage, decided
 * operations with completion, and clean shutdown, all through the native library.
 */
class NativeFlowTest {
	private record Packet(boolean toServer, int clientConn, int peerLink, int channel, byte[] bytes, boolean peer) {}

	static final class World implements AutoCloseable {
		final LmpConfig config = new LmpConfig();
		final ArrayDeque<Packet> wire = new ArrayDeque<>();
		final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
		final CoreServer server;
		final Map<Integer, CoreClient> clients = new HashMap<>();
		final Map<Integer, int[]> links = new HashMap<>();
		final Map<Integer, Integer> ports = new HashMap<>();
		final List<String> events = new ArrayList<>();
		int nextLink = 1;
		long now = 1_000_000;
		long serverRtt = 40_000;

		static final class Screen implements CoreClient.OperationsHandler {
			final List<String> log;
			Screen(List<String> log) { this.log = log; }
			public void preview(long publisher, long sequence, byte[] payload) { log.add("show " + sequence); }
			public void settle(long publisher, long sequence, CoreClient.OperationOutcome outcome) { log.add(outcome + " " + sequence); }
			public void complete(long publisher, long sequence) { log.add("complete " + sequence); }
		}

		World() {
			server = new CoreServer(config, 7, (conn, channel, bytes) -> wire.add(new Packet(false, conn, 0, channel, bytes, false)));
			server.serverWait = 50_000;
		}

		int join(int conn, int mode, CoreClient.OperationsHandler handler) {
			int port = 30000 + conn;
			ports.put(port, conn);
			CoreClient client = new CoreClient(config, new CoreClient.Host() {
				public void sendUpstream(int channel, byte[] record) {
					wire.add(new Packet(true, conn, 0, channel, record, false));
				}
				public boolean sendPeer(int link, int channel, byte[] record) {
					int[] other = links.get(link);
					if (other == null) return false;
					wire.add(new Packet(false, other[0], other[1], channel, record, true));
					return true;
				}
				public void dial(long pair, int ipv4, int targetPort) {
					tasks.add(() -> {
						Integer target = ports.get(targetPort);
						if (target == null) return;
						int mine = nextLink++, theirs = nextLink++;
						links.put(mine, new int[] {target, theirs});
						links.put(theirs, new int[] {conn, mine});
						clients.get(conn).peerConnected(mine, pair, ipv4, targetPort, now);
						clients.get(target).peerConnected(theirs, 0, 0x7F000001, port, now);
					});
				}
				public void hangup(int link) {
					tasks.add(() -> {
						int[] other = links.remove(link);
						if (other != null && links.remove(other[1]) != null) {
							CoreClient otherClient = clients.get(other[0]);
							if (otherClient != null) otherClient.peerClosed(other[1], now);
						}
					});
				}
			}, mode);
			if (handler != null) client.operations(handler);
			clients.put(conn, client);
			long id = server.connect(conn, conn, 0x7F000001, 40000 + conn);
			assertNotEquals(0, id);
			client.rtt = serverRtt;
			client.hello(port);
			pump();
			return conn;
		}

		void pump() {
			for (int guard = 0; guard < 100_000 && (!tasks.isEmpty() || !wire.isEmpty()); guard++) {
				while (!tasks.isEmpty()) tasks.poll().run();
				Packet p = wire.poll();
				if (p == null) break;
				if (p.toServer) server.receive(p.clientConn, p.channel, p.bytes, now);
				else if (p.peer) {
					CoreClient c = clients.get(p.clientConn);
					if (c != null) c.receivePeer(p.peerLink, p.channel, p.bytes, now);
				} else {
					CoreClient c = clients.get(p.clientConn);
					if (c != null) c.receiveUpstream(p.channel, p.bytes, now);
				}
			}
		}

		void run(long micros) {
			long end = now + micros;
			while (now < end) {
				now += 10_000;
				for (CoreClient c : clients.values()) c.service(now);
				server.service(now);
				pump();
			}
		}

		@Override
		public void close() {
			for (CoreClient c : clients.values()) c.close();
			server.close();
		}
	}

	@Test
	void directPreviewFlowThroughNativeCore() {
		World w = new World();
		try {
			List<String> screen = new ArrayList<>();
			w.join(1, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, new World.Screen(new ArrayList<>()));
			w.join(2, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, new World.Screen(screen));
			w.run(200_000);
			CoreClient a = w.clients.get(1), b = w.clients.get(2);
			assertTrue(a.welcomed() && b.welcomed());
			assertNotNull(a.session);
			assertEquals(2, a.playerOf(b.session));
			w.server.interest(1, 2, true, w.now);
			w.pump();
			w.run(1_200_000);
			assertEquals(1, w.server.grants().size(), "policy should grant a -> b after measurement");
			assertEquals(1, a.grants().size());
			assertEquals(1, b.grants().size());
			CoreServer.SessionInfo info = w.server.session(1);
			assertNotNull(info);
			assertTrue(info.hello && info.peers() && info.operations());
			assertTrue(w.server.metrics.introductions >= 1 && w.server.metrics.grants >= 1);
			// A 40-byte covered action element (the Minecraft Action size) previews and is covered.
			byte[] element = new byte[40];
			for (int i = 0; i < element.length; i++) element[i] = (byte)(i + 1);
			long seq = a.nextSequence();
			assertEquals(1, a.publish(seq, element, w.now));
			w.pump();
			CoreClient.Publisher p = b.publisher(a.session);
			assertNotNull(p);
			assertArrayEquals(element, p.elementAt(seq));
			assertArrayEquals(element, p.latest(w.now, w.config.expiry));
			w.now += 10_000;
			w.server.coverage(1, seq);
			w.pump();
			assertEquals(seq, b.publisher(a.session).coverage);
			assertNull(b.publisher(a.session).latest(w.now, w.config.expiry));
			assertTrue(b.metrics.coverageReceived >= 1);
			assertTrue(b.metrics.leadCount >= 1 && b.metrics.leadSum > 0, "coverage should record preview lead");
			// A decided operation previews, settles accepted, then completes exactly once.
			byte[] punch = {1};
			long op = a.submit(punch, w.now);
			assertEquals(1, op);
			w.pump();
			assertEquals(List.of("show 1"), screen);
			assertEquals(1, w.server.open(1, 1));
			assertEquals(0, w.server.open(1, 2));
			w.server.decide(1, op, true);
			w.pump();
			assertEquals(List.of("show 1", "ACCEPTED 1"), screen);
			w.server.complete(1, op);
			w.pump();
			assertEquals(List.of("show 1", "ACCEPTED 1", "complete 1"), screen);
			assertEquals(0, b.operationsPending());
			// Stopping interest revokes the route on both sides and removes the membership.
			w.server.interest(1, 2, false, w.now);
			w.pump();
			assertTrue(a.grants().isEmpty() && b.grants().isEmpty());
		} finally {
			w.close();
		}
	}

	@Test
	void relayModeAndPauseWorkThroughNativeCore() {
		World w = new World();
		try {
			List<String> screen = new ArrayList<>();
			w.join(1, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, new World.Screen(new ArrayList<>()));
			w.join(2, Lmp.MODE_RELAY | Lmp.MODE_OPERATIONS, new World.Screen(screen));
			w.run(200_000);
			CoreClient a = w.clients.get(1), b = w.clients.get(2);
			w.server.interest(1, 2, true, w.now);
			w.pump();
			byte[] element = {7, 8, 9, 10};
			w.server.relay(1, 1, element);
			w.pump();
			assertEquals(1, b.metrics.relayedReceived);
			CoreClient.Publisher p = b.publisher(a.session);
			assertNotNull(p);
			assertArrayEquals(element, p.latest(w.now, w.config.expiry));
			assertEquals(1, a.submit(new byte[] {1}, w.now));
			w.pump();
			assertEquals(List.of("show 1"), screen);
			w.server.decide(1, 1, true);
			w.server.complete(1, 1);
			w.pump();
			assertEquals(List.of("show 1", "ACCEPTED 1", "complete 1"), screen);
			long relayedBefore = b.metrics.relayedReceived;
			w.server.relay = false;
			w.server.relay(1, 2, element);
			w.pump();
			assertEquals(relayedBefore, b.metrics.relayedReceived);
			w.server.paused = true;
			w.server.service(w.now);
			w.pump();
			assertTrue(b.grants().isEmpty());
			w.server.paused = false;
		} finally {
			w.close();
		}
	}


	@Test
	void javaPolicyHonoursModeSavingAndCaps() {
		World adaptive = new World();
		try {
			adaptive.server.serverWait = 0;
			adaptive.serverRtt = 1_000;
			adaptive.join(1, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, null);
			adaptive.join(2, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, null);
			adaptive.run(100_000);
			adaptive.server.interest(1, 2, true, adaptive.now);
			adaptive.pump();
			adaptive.run(1_200_000);
			assertTrue(adaptive.server.grants().isEmpty(), "adaptive saving below threshold must not grant");
		} finally {
			adaptive.close();
		}
		World random = new World();
		try {
			random.server.serverWait = 0;
			random.serverRtt = 1_000;
			random.config.incomingCap = 1;
			random.join(1, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, null);
			random.join(2, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, null);
			random.join(3, Lmp.MODE_PEERS | Lmp.MODE_RANDOM | Lmp.MODE_OPERATIONS, null);
			random.run(100_000);
			random.server.interest(1, 3, true, random.now);
			random.server.interest(2, 3, true, random.now);
			random.pump();
			random.run(1_200_000);
			assertEquals(1, random.server.grants().size(), "random grants without saving but within the incoming cap");
		} finally {
			random.close();
		}
		World mesh = new World();
		try {
			mesh.server.serverWait = 0;
			mesh.serverRtt = 1_000;
			mesh.config.incomingCap = 1;
			mesh.join(1, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, null);
			mesh.join(2, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, null);
			mesh.join(3, Lmp.MODE_PEERS | Lmp.MODE_MESH | Lmp.MODE_OPERATIONS, null);
			mesh.run(100_000);
			mesh.server.interest(1, 3, true, mesh.now);
			mesh.server.interest(2, 3, true, mesh.now);
			mesh.pump();
			mesh.run(1_200_000);
			assertEquals(2, mesh.server.grants().size(), "mesh grants every reachable peer regardless of caps");
		} finally {
			mesh.close();
		}
	}

	@Test
	void handlesAreCleanAcrossRepeatedStarts() {
		for (int i = 0; i < 3; i++) {
			World w = new World();
			try {
				w.join(1, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS, null);
				w.run(50_000);
				assertTrue(w.clients.get(1).welcomed());
			} finally {
				w.close();
			}
		}
	}
}
