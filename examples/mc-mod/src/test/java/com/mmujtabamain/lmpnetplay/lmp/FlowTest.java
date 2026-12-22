package com.mmujtabamain.lmpnetplay.lmp;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The direct-preview profile end to end in memory: clients and a server, introductions, peer
 * hello, probes, a grant, previews, coverage, revocation and the safety rules.
 */
class FlowTest {
	@Test
	void recentLeadDropsOldDelaysWithoutChangingSessionTotals() {
		var metrics = new LmpClient.Metrics();
		assertEquals(-1, metrics.recentLead(0));
		metrics.recordLead(0, 475 * Lmp.MS);
		metrics.recordLead(500 * Lmp.MS, 25 * Lmp.MS);
		assertEquals(250 * Lmp.MS, metrics.recentLead(500 * Lmp.MS));
		assertEquals(25 * Lmp.MS, metrics.recentLead(Lmp.SEC));
		assertEquals(-1, metrics.recentLead(2 * Lmp.SEC));
		assertEquals(500 * Lmp.MS, metrics.leadSum);
		assertEquals(2, metrics.leadCount);
	}

	record Packet(int to, int channel, byte[] bytes, boolean peer, int link) {}

	/** An in-memory world: a server, clients by connection number, and peer links. */
	static final class World {
		final ArrayDeque<Packet> wire = new ArrayDeque<>();
		final LmpConfig config = new LmpConfig();
		final LmpServer server = new LmpServer(config, 7, (conn, ch, b) -> wire.add(new Packet(-conn, ch, b, false, 0)));
		final Map<Integer, LmpClient> clients = new HashMap<>();
		final Map<Integer, int[]> links = new HashMap<>(); // link id -> {other client conn, link id there}
		int nextLink = 1;
		long now = 1_000_000;
		long serverRtt = 40_000;

		LmpClient join(int conn) {
			return join(conn, Lmp.MODE_PEERS);
		}

		LmpClient join(int conn, int mode) {
			return join(conn, mode, null);
		}

		LmpClient join(int conn, int mode, Operations.Handler operations) {
			int port = 30000 + conn;
			LmpClient[] self = new LmpClient[1];
			LmpClient c = new LmpClient(config, new LmpClient.Host() {
				public void sendUpstream(int channel, byte[] record) {
					wire.add(new Packet(conn, channel, record, false, 0));
				}

				public boolean sendPeer(int link, int channel, byte[] record) {
					int[] other = links.get(link);
					if (other == null) return false;
					wire.add(new Packet(other[0], channel, record, true, other[1]));
					return true;
				}

				public void dial(long pair, int ipv4, int targetPort) {
					int target = targetPort - 30000;
					int mine = nextLink++, theirs = nextLink++;
					links.put(mine, new int[] {target, theirs});
					links.put(theirs, new int[] {conn, mine});
					self[0].peerConnected(mine, pair, ipv4, targetPort, now);
					clients.get(target).peerConnected(theirs, 0, 0x7F000001, 30000 + conn, now);
				}

				public void hangup(int link) {
					// Like a closed TCP link: the other side hears of it.
					int[] other = links.remove(link);
					if (other != null && links.remove(other[1]) != null) clients.get(other[0]).peerClosed(other[1], now);
				}
			}, mode);
			self[0] = c;
			if (operations != null) c.operations(operations);
			clients.put(conn, c);
			server.connect(conn, conn, 0x7F000001, 40000 + conn);
			c.rtt = serverRtt;
			c.hello(port);
			pump();
			return c;
		}

		void pump() {
			for (int guard = 0; !wire.isEmpty() && guard < 100_000; guard++) {
				Packet p = wire.poll();
				if (p.to < 0) clients.get(-p.to).receiveUpstream(p.channel, p.bytes, now);
				else if (p.peer) clients.get(p.to).receivePeer(p.link, p.channel, p.bytes, now);
				else server.receive(p.to, p.channel, p.bytes, now);
			}
		}

		void run(long micros) {
			for (long t = 0; t < micros; t += 10_000) {
				now += 10_000;
				for (LmpClient c : clients.values()) c.service(now);
				server.service(now);
				pump();
			}
		}

		/** Two clients where b sees a, with a route granted. */
		LmpClient[] pairWithRoute() {
			server.serverWait = 50_000;
			LmpClient a = join(1), b = join(2);
			run(500_000);
			server.interest(1, 2, true, now);
			run(1_000_000);
			return new LmpClient[] {a, b};
		}
	}

	@Test
	void interestLeadsToIntroductionProbeAndGrantThenPreviewsArriveDirect() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		LmpClient a = ab[0], b = ab[1];
		assertEquals(2, a.playerOf(b.session));
		assertEquals(1, w.server.grants().size(), "a -> b granted");
		LmpServer.Grant g = w.server.grants().get(0);
		assertEquals(a.session, g.publisher.id);
		assertEquals(b.session, g.subscriber.id);
		assertTrue(a.links().get(0).rtt >= 0, "a measured the link");

		byte[] element = {1, 2, 3, 4, 5};
		long seq = a.nextSequence();
		assertEquals(1, a.publish(seq, element, w.now));
		w.pump();
		LmpClient.Publisher p = b.publisher(a.session);
		assertArrayEquals(element, p.latest(w.now, w.config.expiry));
		assertTrue(b.direct(a.session, w.now, 100_000));

		// Coverage settles it: the authoritative state now includes the action.
		w.server.coverage(1, seq);
		w.pump();
		assertNull(p.latest(w.now, w.config.expiry));
		assertEquals(1, b.metrics.leadCount);
	}

	@Test
	void redundantBatchesStoreEachSequenceOnceAndLatePreviewsAreDropped() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		LmpClient a = ab[0], b = ab[1];
		for (int i = 0; i < 5; i++) {
			a.publish(a.nextSequence(), new byte[] {(byte) i, 0, 0, 0}, w.now);
			w.pump();
		}
		assertEquals(5, b.metrics.previewsReceived, "five unique sequences");
		assertTrue(b.metrics.duplicates >= 4, "the redundant copies were recognised");
		assertArrayEquals(new byte[] {4, 0, 0, 0}, b.publisher(a.session).latest(w.now, w.config.expiry));
		w.server.coverage(1, 5);
		w.pump();
		a.publish(4, new byte[] {9, 0, 0, 0}, w.now);
		w.pump();
		assertTrue(b.metrics.late > 0, "previews at or below coverage are late");
	}

	@Test
	void previewsExpireWhenNeverCovered() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		ab[0].publish(ab[0].nextSequence(), new byte[] {1}, w.now);
		w.pump();
		assertNotNull(ab[1].publisher(ab[0].session).latest(w.now, w.config.expiry));
		assertNull(ab[1].publisher(ab[0].session).latest(w.now + w.config.expiry + 1, w.config.expiry));
	}

	@Test
	void stoppingInterestRevokesTheRoute() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		assertEquals(1, w.server.grants().size());
		w.server.interest(1, 2, false, w.now);
		w.pump();
		assertTrue(w.server.grants().isEmpty());
		assertEquals(0, ab[0].publish(ab[0].nextSequence(), new byte[] {1}, w.now), "no route, nothing sent");
		assertTrue(ab[1].grants().isEmpty());
	}

	@Test
	void noRouteWhenTheDirectPathDoesNotPay() {
		World w = new World();
		w.serverRtt = 1_000;
		w.server.serverWait = 0;
		LmpClient a = w.join(1), b = w.join(2);
		w.run(500_000);
		w.server.interest(1, 2, true, w.now);
		w.run(1_000_000);
		assertTrue(w.server.grants().isEmpty(), "saving under 10 ms: no grant");
		assertNotNull(b.publisher(a.session), "the membership exists all the same");
	}

	@Test
	void interestBothWaysSharesOneLinkWithARouteEachWay() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		w.server.interest(2, 1, true, w.now);
		w.run(500_000);
		assertEquals(2, w.server.grants().size());
		assertEquals(1, ab[0].links().size(), "one physical link per pair");
		assertEquals(1, ab[1].publish(ab[1].nextSequence(), new byte[] {7}, w.now));
		w.pump();
		assertArrayEquals(new byte[] {7}, ab[0].publisher(ab[1].session).latest(w.now, w.config.expiry));
	}

	@Test
	void leasesAreRenewedAndExpireWithoutRenewal() {
		World w = new World();
		w.pairWithRoute();
		assertEquals(1, w.server.grants().size());
		w.run(35_000_000);
		assertEquals(1, w.server.grants().size(), "renewed every 10 s");
		w.now += w.config.lease + 1;
		w.server.service(w.now);
		assertTrue(w.server.grants().isEmpty(), "unrenewed for a lease: revoked");
	}

	@Test
	void peersCannotForgePreviewsOrAuthority() {
		World w = new World();
		w.server.serverWait = 50_000;
		LmpClient a = w.join(1), b = w.join(2), c = w.join(3);
		w.run(500_000);
		w.server.interest(1, 2, true, w.now);
		w.server.interest(3, 2, true, w.now);
		w.run(1_000_000);
		LmpClient.Grant ab = a.grants().get(0);
		int linkAtB = -1;
		for (LmpClient.Link l : b.links()) if (l.session == c.session) linkAtB = l.id;
		assertTrue(linkAtB > 0);
		// c sends on its own link a preview that claims a's grant and session.
		byte[] forged = Codec.encode(new Msg(MsgType.PREVIEW, ab.id, a.session, LmpServer.MOVEMENT_STREAM, 99)
			.flags(Lmp.FLAG_COVERED | 1).payload(new byte[] {1}));
		long before = b.metrics.unauthorized;
		b.receivePeer(linkAtB, Lmp.CHANNEL_PREVIEW, forged, w.now);
		assertEquals(before + 1, b.metrics.unauthorized, "grant, publisher and link must all match");
		// A GRANT over a peer link is never accepted.
		byte[] grant = Codec.encode(new Msg(MsgType.GRANT, 5, c.session, b.session, c.session, 1, 1, 30000));
		long invalid = b.metrics.peerInvalid;
		b.receivePeer(linkAtB, Lmp.CHANNEL_CONTROL, grant, w.now);
		assertEquals(invalid + 1, b.metrics.peerInvalid);
	}

	@Test
	void aPeerHelloMustMatchTheServersIntroduction() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		LmpClient b = ab[1];
		LmpClient.Link l = b.links().get(0);
		byte[] wrong = Codec.encode(new Msg(MsgType.PEER_HELLO, l.pair, 12345, b.session, 0));
		long before = b.metrics.hellosRejected;
		b.receivePeer(l.id, Lmp.CHANNEL_CONTROL, wrong, w.now);
		assertEquals(before + 1, b.metrics.hellosRejected);
	}

	@Test
	void clientsWithoutHelloGetNothing() {
		World w = new World();
		w.server.connect(9, 9, 0x7F000001, 1);
		w.server.interest(9, 9, true, w.now);
		w.server.coverage(9, 3);
		assertTrue(w.wire.isEmpty(), "a vanilla client never receives LMP records");
		w.server.receive(9, Lmp.CHANNEL_CONTROL, Codec.encode(new Msg(MsgType.RTT_REPORT, 5)), w.now);
		assertEquals(1, w.server.metrics.invalid, "nothing before HELLO");
	}

	@Test
	void disconnectRevokesEverything() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		w.server.disconnect(1);
		w.pump();
		assertTrue(w.server.grants().isEmpty());
		assertTrue(ab[1].grants().isEmpty());
		assertNull(ab[1].playerOf(ab[0].session));
	}

	// ---------------------------------------------------------------------------------------
	// Modes and live settings (the mod's /config and Mod Menu settings).

	static byte[] element(int v) {
		byte[] e = new byte[40];
		e[0] = (byte) v;
		return e;
	}

	@Test
	void relayModeGetsActionsFromTheServerWithoutARoute() {
		World w = new World();
		w.server.serverWait = 50_000;
		LmpClient a = w.join(1), b = w.join(2, Lmp.MODE_RELAY);
		w.run(500_000);
		w.server.interest(1, 2, true, w.now);
		w.run(1_000_000);
		assertTrue(w.server.grants().isEmpty(), "a relay-mode client gets no direct route");
		assertTrue(b.links().isEmpty());
		w.server.relay(1, 5, element(9));
		w.pump();
		LmpClient.Publisher p = b.publisher(a.session);
		assertArrayEquals(element(9), p.latest(w.now, Lmp.SEC));
		assertEquals(1, b.metrics.relayedReceived);
		assertTrue(b.relayed(a.session, w.now, 500_000));
		w.server.coverage(1, 5);
		w.pump();
		assertNull(p.latest(w.now, Lmp.SEC), "coverage settles relayed actions like previews");
	}

	@Test
	void relayGoesOnlyToRelayModeSubscribersAndStopsWhenSwitchedOff() {
		World w = new World();
		LmpClient a = w.join(1), b = w.join(2, Lmp.MODE_PEERS), c = w.join(3, Lmp.MODE_RELAY), d = w.join(4, Lmp.MODE_RELAY);
		w.run(500_000);
		w.server.interest(1, 2, true, w.now);
		w.server.interest(1, 3, true, w.now);
		w.run(1_000_000);
		w.server.relay(1, 1, element(1));
		w.pump();
		assertEquals(0, b.metrics.relayedReceived, "adaptive clients get no relay");
		assertEquals(1, c.metrics.relayedReceived);
		assertEquals(0, d.metrics.relayedReceived, "not interested: nothing relayed");
		w.server.relay = false;
		w.server.relay(1, 2, element(2));
		w.pump();
		assertEquals(1, c.metrics.relayedReceived, "server relay off");
	}

	@Test
	void lmpOnGetsTheRelayUntilADirectRouteForms() {
		// The client's "LMP on" switch: adaptive direct routes plus the server relay (MODE_PEERS | MODE_RELAY).
		World w = new World();
		w.server.serverWait = 50_000;
		LmpClient a = w.join(1), b = w.join(2, Lmp.MODE_PEERS | Lmp.MODE_RELAY);
		w.run(500_000);
		w.server.interest(1, 2, true, w.now);
		w.server.relay(1, a.nextSequence(), element(1));
		w.pump();
		assertEquals(1, b.metrics.relayedReceived, "relayed while the route is still being measured");
		w.run(1_000_000);
		assertEquals(1, w.server.grants().size(), "and the direct route still forms");
		long seq = a.nextSequence();
		a.publish(seq, element(2), w.now);
		w.server.relay(1, seq, element(2));
		w.pump();
		assertArrayEquals(element(2), b.publisher(a.session).latest(w.now, Lmp.SEC), "the same action from both paths is one operation");
	}

	@Test
	void meshAndRandomGrantRoutesThatAdaptiveRefuses() {
		for (int mode : new int[] {Lmp.MODE_PEERS | Lmp.MODE_MESH, Lmp.MODE_PEERS | Lmp.MODE_RANDOM}) {
			World w = new World();
			w.serverRtt = 1_000;
			w.server.serverWait = 0;
			LmpClient a = w.join(1), b = w.join(2, mode);
			w.run(500_000);
			w.server.interest(1, 2, true, w.now);
			w.run(1_000_000);
			assertEquals(1, w.server.grants().size(), "mode " + mode + ": route without a measured saving");
			assertEquals(1, b.grants().size());
		}
	}

	@Test
	void randomKeepsTheCapsMeshIgnoresThem() {
		for (boolean mesh : new boolean[] {false, true}) {
			World w = new World();
			w.config.incomingCap = 1;
			int mode = Lmp.MODE_PEERS | (mesh ? Lmp.MODE_MESH : Lmp.MODE_RANDOM);
			LmpClient s = w.join(1, mode), p1 = w.join(2), p2 = w.join(3);
			w.run(500_000);
			w.server.interest(2, 1, true, w.now);
			w.server.interest(3, 1, true, w.now);
			w.run(3_000_000);
			assertEquals(mesh ? 2 : 1, s.grants().size(), mesh ? "mesh: every reachable peer" : "random: within the incoming cap");
		}
	}

	@Test
	void switchingToServerModeLiveClosesLinksAndRevokesRoutes() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		assertFalse(w.server.grants().isEmpty());
		ab[1].setMode(0, 30002);
		w.run(200_000);
		assertTrue(w.server.grants().isEmpty(), "the server revokes on the later HELLO");
		assertTrue(ab[1].grants().isEmpty());
		assertTrue(ab[1].links().isEmpty(), "links hung up");
		assertTrue(ab[0].grants().isEmpty(), "the publisher hears of it too");
		ab[1].setMode(Lmp.MODE_PEERS, 30002);
		w.run(1_500_000);
		assertEquals(1, w.server.grants().size(), "back to adaptive: the route forms again");
	}

	@Test
	void pausingTheServerRevokesRoutesAndHoldsNewOnes() {
		World w = new World();
		LmpClient[] ab = w.pairWithRoute();
		w.server.paused = true;
		w.run(200_000);
		assertTrue(w.server.grants().isEmpty());
		assertTrue(ab[1].grants().isEmpty());
		w.server.relay(1, 1, element(1));
		w.run(1_000_000);
		assertTrue(w.server.grants().isEmpty(), "no new routes while LMP is off");
		w.server.paused = false;
		w.run(1_500_000);
		assertEquals(1, w.server.grants().size(), "LMP on again: the route comes back");
	}

	@Test
	void capsChangedOnTheServerApplyToNewRoutesAtOnce() {
		World w = new World();
		w.config.incomingCap = 0;
		LmpClient a = w.join(1), b = w.join(2);
		w.run(500_000);
		w.server.interest(1, 2, true, w.now);
		w.run(1_000_000);
		assertTrue(w.server.grants().isEmpty(), "incoming cap 0");
		w.config.incomingCap = 4;
		w.run(1_500_000);
		assertEquals(1, w.server.grants().size(), "raised live: the pair is reconsidered");
	}
}
