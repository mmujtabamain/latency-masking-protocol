package com.mmujtabamain.lmpmc.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Simulated transport delay: FIFO per direction, live values, cleanup on removal. */
class DelayHandlerTest
{
    private static ByteBuf b(int value)
    {
        return Unpooled.buffer().writeByte(value);
    }

    private static void waitMs(EmbeddedChannel channel, long millis) throws InterruptedException
    {
        long until = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < until)
        {
            Thread.sleep(5);
            channel.runScheduledPendingTasks();
        }
    }

    private static DelayHandler.Direction delay(java.util.function.IntSupplier supplier)
    {
        return new DelayHandler.Direction(supplier);
    }

    @Test
    void zeroDelayPassesStraightThrough()
    {
        EmbeddedChannel channel = new EmbeddedChannel(new DelayHandler(
            delay(() -> 0), delay(() -> 0)));
        assertTrue(channel.writeInbound(b(1)));
        assertTrue(channel.writeOutbound(b(2)));
        assertEquals(1, ((ByteBuf) channel.readInbound()).readByte());
        assertEquals(2, ((ByteBuf) channel.readOutbound()).readByte());
        channel.finishAndReleaseAll();
    }

    @Test
    void inboundIsHeldForTheDelay() throws InterruptedException
    {
        EmbeddedChannel channel = new EmbeddedChannel(new DelayHandler(
            delay(() -> 80), null));
        assertFalse(channel.writeInbound(b(7)));
        waitMs(channel, 25);
        assertNull(channel.readInbound(), "released early");
        waitMs(channel, 100);
        ByteBuf got = channel.readInbound();
        assertNotNull(got, "never released");
        assertEquals(7, got.readByte());
        got.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void outboundIsHeldAndOnlyThatDirection() throws InterruptedException
    {
        EmbeddedChannel channel = new EmbeddedChannel(new DelayHandler(
            null, delay(() -> 80)));
        assertTrue(channel.writeInbound(b(1)));
        assertNotNull(channel.readInbound(), "inbound was delayed too");
        assertFalse(channel.writeOutbound(b(2)));
        assertNull(channel.readOutbound());
        waitMs(channel, 120);
        ByteBuf out = channel.readOutbound();
        assertNotNull(out);
        assertEquals(2, out.readByte());
        out.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void inboundAndOutboundDelaysAreIndependent() throws InterruptedException
    {
        EmbeddedChannel channel = new EmbeddedChannel(new DelayHandler(
            delay(() -> 30), delay(() -> 120)));
        assertFalse(channel.writeInbound(b(1)));
        assertFalse(channel.writeOutbound(b(2)));
        assertNull(channel.readInbound());
        waitMs(channel, 65);
        ByteBuf in = channel.readInbound();
        assertNotNull(in, "inbound held for the outbound delay");
        assertEquals(1, in.readByte());
        in.release();
        assertNull(channel.readOutbound(), "outbound released before its longer delay");
        waitMs(channel, 90);
        ByteBuf out = channel.readOutbound();
        assertNotNull(out);
        assertEquals(2, out.readByte());
        out.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void fifoOrderIsKeptWhenTheLiveDelayShrinksToZero() throws InterruptedException
    {
        AtomicInteger delay = new AtomicInteger(100);
        EmbeddedChannel channel = new EmbeddedChannel(new DelayHandler(
            null, delay(delay::get)));
        assertFalse(channel.writeOutbound(b(1)));
        delay.set(0);
        assertFalse(channel.writeOutbound(b(2)), "second packet overtook the first");
        assertNull(channel.readOutbound());
        waitMs(channel, 140);
        ByteBuf first = channel.readOutbound();
        ByteBuf second = channel.readOutbound();
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(1, first.readByte());
        assertEquals(2, second.readByte());
        first.release();
        second.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void dueTimesAreMonotonicAndNegativeDelaysClampToZero()
    {
        assertEquals(1_000_000_000L + 50_000_000L,
            DelayHandler.due(1_000_000_000L, 50, 0L));
        assertEquals(2_000_000_000L,
            DelayHandler.due(1_000_000_000L, 50, 2_000_000_000L));
        assertEquals(1_000_000_000L, DelayHandler.due(1_000_000_000L, -50, 0L));
        assertEquals(1_000_000_000L, DelayHandler.due(1_000_000_000L, 0, 0L));
    }

    @Test
    void negativeAndLiveSupplierValuesApplyWithoutJitter() throws InterruptedException
    {
        AtomicInteger delay = new AtomicInteger(-20);
        EmbeddedChannel channel = new EmbeddedChannel(new DelayHandler(
            delay(delay::get), null));
        assertTrue(channel.writeInbound(b(3)), "negative live delay must pass through");
        ByteBuf immediate = channel.readInbound();
        assertNotNull(immediate);
        assertEquals(3, immediate.readByte());
        immediate.release();
        delay.set(60);
        assertFalse(channel.writeInbound(b(4)));
        waitMs(channel, 30);
        assertNull(channel.readInbound());
        waitMs(channel, 70);
        ByteBuf held = channel.readInbound();
        assertNotNull(held);
        assertEquals(4, held.readByte());
        held.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void handlerRemovalCancelsTimersAndReleasesHeldBuffers() throws InterruptedException
    {
        EmbeddedChannel channel = new EmbeddedChannel();
        DelayHandler handler = new DelayHandler(delay(() -> 500), delay(() -> 500));
        channel.pipeline().addLast(DelayHandler.NAME, handler);
        ByteBuf inbound = b(1);
        ByteBuf outbound = b(2);
        assertFalse(channel.writeInbound(inbound));
        assertFalse(channel.writeOutbound(outbound));
        assertEquals(1, handler.pendingInbound());
        assertEquals(1, handler.pendingOutbound());
        channel.pipeline().remove(DelayHandler.NAME);
        assertEquals(0, handler.pendingInbound());
        assertEquals(0, handler.pendingOutbound());
        assertEquals(0, inbound.refCnt());
        assertEquals(0, outbound.refCnt());
        waitMs(channel, 40);
        assertNull(channel.readInbound());
        assertNull(channel.readOutbound());
        channel.finishAndReleaseAll();
    }
}
