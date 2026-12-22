package com.mmujtabamain.lmpnetplay.lmp;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Decided operations (spec 9.8) over the whole direct-preview profile, in every arrival order. */
class OperationsTest {
	private static final byte[] PUNCH = {1};
	private static final int ON = Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS;

	/** Records what a viewer is asked to do. */
	static final class Screen implements Operations.Handler {
		final List<String> log = new ArrayList<>();

		public void preview(long publisher, long sequence, byte[] payload) {
			log.add("show " + sequence);
		}

		public void settle(long publisher, long sequence, Operations.Outcome outcome) {
			log.add(outcome + " " + sequence);
		}

		public void complete(long publisher, long sequence) {
			log.add("complete " + sequence);
		}
	}

	private final FlowTest.World w = new FlowTest.World();
	private final Screen screen = new Screen();
	private LmpClient a, b;

	private LmpClient join(int conn, int mode, Screen s) {
		LmpClient c = w.join(conn, mode, s);
		w.run(300_000);
		return c;
	}

	/** Player 1 publishes, player 2 watches with {@code mode}. */
	private void watch(int mode) {
		w.server.serverWait = 50_000;
		a = join(1, ON, new Screen());
		b = join(2, mode, screen);
		w.server.interest(1, 2, true, w.now);
		w.run(1_000_000);
	}

	private void serverHandles(boolean accept) {
		long op = w.server.open(1, 1);
		assertNotEquals(0, op, "the marker came before the packet");
		w.server.decide(1, op, accept);
		assertEquals(0, w.server.open(1, 1), "decided once");
		w.pump();
	}

	@Test
	void previewFirstThenAcceptedSettlesTheShownOne() {
		watch(ON);
		assertEquals(1, a.submit(PUNCH, w.now));
		w.pump();
		assertEquals(List.of("show 1"), screen.log, "shown before the server decided");
		serverHandles(true);
		assertEquals(List.of("show 1", "ACCEPTED 1"), screen.log);
	}

	@Test
	void serverFirstThenTheLatePreviewIsIgnored() {
		watch(ON);
		Msg early = new Msg(MsgType.CANONICAL, 1, 0, a.session, LmpServer.OPERATION_STREAM, 1);
		b.receiveUpstream(early.type.channel, Codec.encode(early), w.now);
		a.submit(PUNCH, w.now);
		w.pump();
		assertEquals(List.of("ACCEPTED 1"), screen.log, "never shown a second time");
	}

	@Test
	void directAndRelayedCopiesAreOneOperation() {
		watch(ON | Lmp.MODE_RELAY);
		assertEquals(1, w.server.grants().size());
		a.submit(PUNCH, w.now);
		w.pump();
		assertEquals(1, w.server.metrics.relayed);
		assertEquals(List.of("show 1"), screen.log);
		serverHandles(true);
		assertEquals(List.of("show 1", "ACCEPTED 1"), screen.log);
	}

	@Test
	void relayAloneWorksWithoutARoute() {
		watch(Lmp.MODE_RELAY | Lmp.MODE_OPERATIONS);
		assertTrue(w.server.grants().isEmpty());
		a.submit(PUNCH, w.now);
		w.pump();
		assertEquals(List.of("show 1"), screen.log);
	}

	@Test
	void aRefusedOperationIsSettledWithoutAResult() {
		watch(ON);
		a.submit(PUNCH, w.now);
		w.pump();
		serverHandles(false);
		assertEquals(List.of("show 1", "REJECTED 1"), screen.log);
	}

	@Test
	void resultsArriveBetweenTheDecisionAndTheCoverage() {
		watch(ON);
		a.submit(PUNCH, w.now);
		a.submit(PUNCH, w.now + 1);
		w.pump();
		serverHandles(true);
		assertEquals(List.of("show 1", "show 2", "EXPIRED 1", "ACCEPTED 2"), screen.log.stream().map(x -> x.replace("REJECTED", "EXPIRED")).toList());
		w.server.complete(1, 2);
		w.server.complete(1, 2);
		w.pump();
		assertEquals("complete 2", screen.log.getLast());
		assertEquals(5, screen.log.size(), "completed once");
		assertEquals(0, b.operations().pending());
		assertEquals(0, b.metrics.coverageReceived, "movement coverage is another stream");
	}

	@Test
	void aLostCoverageCompletesByTime() {
		watch(ON);
		a.submit(PUNCH, w.now);
		w.pump();
		serverHandles(true);
		w.run(w.config.operationExpiry + 100_000);
		assertEquals(List.of("show 1", "ACCEPTED 1", "complete 1"), screen.log);
	}

	@Test
	void anOperationWhosePacketNeverCameIsRejectedByTheNextOne() {
		watch(ON);
		a.submit(PUNCH, w.now);
		a.submit(PUNCH, w.now);
		w.pump();
		serverHandles(true);
		assertEquals(List.of("REJECTED 1", "ACCEPTED 2"), screen.log.stream().filter(s -> !s.startsWith("show")).toList());
	}

	@Test
	void withoutADecisionItExpiresOnceAndIsForgotten() {
		watch(ON);
		a.submit(PUNCH, w.now);
		w.pump();
		w.run(w.config.operationExpiry + 100_000);
		assertEquals(List.of("show 1", "EXPIRED 1"), screen.log);
		serverHandles(true);
		assertEquals(2, screen.log.size(), "a decision after that changes nothing");
		assertEquals(0, b.operations().pending());
	}

	@Test
	void losingTrackOfThePlayerClearsWhatIsPending() {
		watch(ON);
		a.submit(PUNCH, w.now);
		w.pump();
		w.server.interest(1, 2, false, w.now);
		w.pump();
		assertEquals(List.of("show 1", "EXPIRED 1"), screen.log);
		a.submit(PUNCH, w.now);
		w.pump();
		assertEquals(2, screen.log.size(), "no route and no interest: nothing arrives");
	}

	@Test
	void turningLmpOffClearsPendingAndStopsSubmitting() {
		watch(ON);
		a.submit(PUNCH, w.now);
		w.pump();
		b.setMode(0, 0);
		a.setMode(0, 0);
		assertEquals(List.of("show 1", "EXPIRED 1"), screen.log);
		assertEquals(0, a.submit(PUNCH, w.now), "LMP off sends nothing extra");
	}

	@Test
	void olderClientsNeverSeeOperations() {
		w.server.serverWait = 50_000;
		a = join(1, ON, new Screen());
		b = w.join(2, Lmp.MODE_PEERS | Lmp.MODE_RELAY);
		w.run(300_000);
		w.server.interest(1, 2, true, w.now);
		w.run(1_000_000);
		assertEquals(1, w.server.grants().size());
		a.submit(PUNCH, w.now);
		w.pump();
		w.server.decide(1, w.server.open(1, 1), true);
		w.pump();
		assertEquals(0, b.metrics.unauthorized + b.metrics.peerInvalid);
		assertEquals(0, b.submit(PUNCH, w.now), "and it does not submit any");
	}

	@Test
	void turningLmpOnLaterTellsTheOthers() {
		w.server.serverWait = 50_000;
		a = join(1, ON, new Screen());
		b = join(2, 0, screen);
		b.setMode(ON, 30002);
		w.pump();
		w.server.interest(1, 2, true, w.now);
		w.run(1_000_000);
		a.submit(PUNCH, w.now);
		w.pump();
		assertEquals(List.of("show 1"), screen.log);
	}

	@Test
	void aPeerCannotFloodOrSendOversizedOperations() {
		watch(ON);
		for (int i = 0; i < Operations.LIMIT + 5; i++) a.submit(PUNCH, w.now);
		// Only peers' previews: the server's decisions are held back.
		w.wire.removeIf(p -> !p.peer());
		w.pump();
		assertEquals(Operations.LIMIT, screen.log.size());
		assertEquals(5, b.operations().dropped);
		assertThrows(IllegalArgumentException.class, () -> a.submit(new byte[LmpServer.MAX_OPERATION + 1], w.now));
	}

	@Test
	void theServerIgnoresForeignReplayedAndWrongKindSubmits() {
		watch(ON);
		a.submit(PUNCH, w.now);
		w.pump();
		assertEquals(0, w.server.open(1, 2), "another kind of packet does not take it");
		long invalid = w.server.metrics.invalid;
		for (long[] f : new long[][] {{b.session, 2, 9}, {a.session, 1, 9}, {a.session, 2, 1}}) {
			Msg m = new Msg(MsgType.SUBMIT, f).payload(PUNCH);
			w.server.receive(1, m.type.channel, Codec.encode(m), w.now);
		}
		assertEquals(invalid + 3, w.server.metrics.invalid);
		assertEquals(1, w.server.open(1, 1), "the real one is still open");
	}
}
