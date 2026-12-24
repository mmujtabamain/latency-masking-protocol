package com.mmujtabamain.lmpnetplay.net;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** The network simulation stage: everything is held, in order, for the delay read at the time. */
class DelayHandlerTest {
	static ByteBuf b(int v) {
		return Unpooled.buffer().writeByte(v);
	}

	static void waitMs(EmbeddedChannel ch, long ms) throws InterruptedException {
		long until = System.nanoTime() + ms * 1_000_000;
		while (System.nanoTime() < until) {
			Thread.sleep(5);
			ch.runScheduledPendingTasks();
		}
	}

	@Test
	void zeroDelayPassesStraightThrough() {
		EmbeddedChannel ch = new EmbeddedChannel(new DelayHandler(new DelayHandler.Direction(() -> 0, null), new DelayHandler.Direction(() -> 0, () -> 0)));
		ch.writeInbound(b(1));
		ch.writeOutbound(b(2));
		assertEquals(1, ((ByteBuf) ch.readInbound()).readByte());
		assertEquals(2, ((ByteBuf) ch.readOutbound()).readByte());
	}

	@Test
	void inboundIsHeldForTheDelay() throws InterruptedException {
		EmbeddedChannel ch = new EmbeddedChannel(new DelayHandler(new DelayHandler.Direction(() -> 80, null), null));
		ch.writeInbound(b(7));
		waitMs(ch, 30);
		assertNull(ch.readInbound(), "released early");
		waitMs(ch, 90);
		ByteBuf got = ch.readInbound();
		assertNotNull(got, "never released");
		assertEquals(7, got.readByte());
	}

	@Test
	void outboundIsHeldAndOnlyThatDirection() throws InterruptedException {
		EmbeddedChannel ch = new EmbeddedChannel(new DelayHandler(null, new DelayHandler.Direction(() -> 80, null)));
		ch.writeInbound(b(1));
		assertNotNull(ch.readInbound(), "inbound was delayed too");
		ch.writeOutbound(b(2));
		assertNull(ch.readOutbound());
		waitMs(ch, 120);
		assertEquals(2, ((ByteBuf) ch.readOutbound()).readByte());
	}

	@Test
	void inboundAndOutboundDelaysAreIndependent() throws InterruptedException {
		EmbeddedChannel ch = new EmbeddedChannel(new DelayHandler(new DelayHandler.Direction(() -> 30, null),
			new DelayHandler.Direction(() -> 120, null)));
		ch.writeInbound(1);
		ch.writeOutbound(2);
		assertNull(ch.readInbound());
		waitMs(ch, 70);
		assertEquals(1, ch.<Integer>readInbound(), "inbound held for the outbound delay");
		assertNull(ch.readOutbound(), "outbound released before its longer delay");
		waitMs(ch, 90);
		assertEquals(2, ch.<Integer>readOutbound());
		ch.finishAndReleaseAll();
	}

	@Test
	void orderIsKeptWhenTheDelayShrinks() throws InterruptedException {
		AtomicInteger delay = new AtomicInteger(100);
		EmbeddedChannel ch = new EmbeddedChannel(new DelayHandler(null, new DelayHandler.Direction(delay::get, null)));
		ch.writeOutbound(b(1));
		delay.set(0); // a live change: the next packet may not overtake the first
		ch.writeOutbound(b(2));
		assertNull(ch.readOutbound(), "the second packet overtook the first");
		waitMs(ch, 150);
		assertEquals(1, ((ByteBuf) ch.readOutbound()).readByte());
		assertEquals(2, ((ByteBuf) ch.readOutbound()).readByte());
	}

	@Test
	void jitterStaysWithinBoundsAndKeepsOrder() throws InterruptedException {
		EmbeddedChannel ch = new EmbeddedChannel(new DelayHandler(null, new DelayHandler.Direction(() -> 20, () -> 40)));
		for (int i = 0; i < 50; i++) ch.writeOutbound(b(i));
		waitMs(ch, 120);
		for (int i = 0; i < 50; i++) {
			ByteBuf got = ch.readOutbound();
			assertNotNull(got, "packet " + i + " still held after delay + jitter");
			assertEquals(i, got.readByte());
		}
	}

	@Test
	void dueTimeNeverPrecedesThePreviousOne() {
		assertEquals(1_000_000_000L + 50_000_000L, DelayHandler.due(1_000_000_000L, 50, 0));
		assertEquals(2_000_000_000L, DelayHandler.due(1_000_000_000L, 50, 2_000_000_000L));
	}
}
