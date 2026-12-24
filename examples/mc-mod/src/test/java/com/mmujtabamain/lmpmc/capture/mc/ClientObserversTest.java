package com.mmujtabamain.lmpmc.capture.mc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ClientObserversTest
{
    @Test
    void movementObserverPublishesOnlyChangesAndRejectsNonFiniteSamples()
    {
        List<CaptureObservation> sent = new ArrayList<>();
        ClientMovementObserver observer = new ClientMovementObserver(sent::add);
        assertTrue(observer.observe(1, 2, 3, 10, 20, 30, true, false, false, false, false));
        assertFalse(observer.observe(1, 2, 3, 10, 20, 30, true, false, false, false, false));

        assertTrue(observer.observe(1.5, 2, 3, 10, 20, 30, true, true, false, false, false));
        assertFalse(observer.observe(Double.NaN, 2, 3, 10, 20, 30, true, false, false, false, false));
        assertEquals(2, sent.size());
        assertEquals(2, observer.publishedCount());
        assertEquals(1, observer.unchangedCount());
        assertEquals(1, observer.rejectedCount());
        assertEquals(4, observer.sampleCount());

        observer.syncBaseline(5, 6, 7, 0, 0, 0, false, false, false, false, false);
        assertEquals(1, observer.suppressedCount());
        assertFalse(observer.observe(5, 6, 7, 0, 0, 0, false, false, false, false, false));
        assertTrue(observer.observe(5, 6, 8, 0, 0, 0, false, false, false, false, false));

        observer.reset();
        assertNull(observer.lastPublished());
        assertTrue(observer.observe(1, 2, 3, 10, 20, 30, true, false, false, false, false));
    }

    @Test
    void statusObserverDeduplicatesAndRejectsUnboundedOrInvalidStacks()
    {
        List<CaptureObservation> sent = new ArrayList<>();
        ClientStatusObserver observer = new ClientStatusObserver(sent::add);
        OwnedBytes emptyHand = new OwnedBytes(new byte[] { 0 });
        OwnedBytes sword = new OwnedBytes(new byte[] { 1, 2, 3 });

        assertTrue(observer.observe(1, sword, emptyHand));
        assertFalse(observer.observe(1, new OwnedBytes(new byte[] { 1, 2, 3 }),
            new OwnedBytes(new byte[] { 0 })));
        assertTrue(observer.observe(3, OwnedBytes.EMPTY, sword));
        assertFalse(observer.observe(4, OwnedBytes.EMPTY, sword));
        assertFalse(observer.observe(0, new OwnedBytes(new byte[61]), OwnedBytes.EMPTY));

        assertEquals(2, sent.size());
        CaptureObservation.Status last = assertInstanceOf(CaptureObservation.Status.class,
            sent.get(1));
        assertEquals(3, last.livingFlags());
        assertTrue(last.mainHand().isEmpty());
        assertEquals(3, last.offHand().length());
        assertEquals(2, observer.publishedCount());
        assertEquals(1, observer.unchangedCount());
        assertEquals(2, observer.rejectedCount());
    }

    @Test
    void predictionObserverKeepsFirstOutermostBlockPerSequenceAndClearsOnAck()
    {
        List<CaptureObservation> sent = new ArrayList<>();
        ClientPredictionObserver observer =
            new ClientPredictionObserver(sent::add, Thread.currentThread(), 4, 3);

        assertTrue(observer.observeOutermostPredictedBlock(1, 100L, 11, false));
        // Secondary/nested update in the same sequence is ignored.
        assertFalse(observer.observeOutermostPredictedBlock(1, 200L, 12, false));
        // Block entity states never enter the queue, but the sequence is consumed.
        assertFalse(observer.observeOutermostPredictedBlock(2, 300L, 13, true));
        assertFalse(observer.observeOutermostPredictedBlock(2, 400L, 14, false));
        // Invalid sequence/state ids are counted and ignored.
        assertFalse(observer.observeOutermostPredictedBlock(0, 500L, 15, false));
        assertFalse(observer.observeOutermostPredictedBlock(3, 500L, -1, false));
        assertTrue(observer.observeOutermostPredictedBlock(4, 600L, 16, false));

        assertEquals(2, sent.size());
        assertEquals(2, observer.acceptedCount());
        assertEquals(1, observer.skippedBlockEntityCount());
        assertEquals(2, observer.ignoredSecondaryCount());
        assertEquals(2, observer.rejectedCount());
        assertEquals(2, observer.pendingCount());

        assertEquals(1, observer.acknowledge(1));
        assertEquals(1, observer.pendingCount());
        assertEquals(1, observer.acknowledgedCount());
        assertEquals(0, observer.tick());
        assertEquals(0, observer.tick());
        assertEquals(0, observer.tick());
        assertEquals(1, observer.tick());
        assertEquals(0, observer.pendingCount());
        assertEquals(1, observer.expiredCount());

        // Bounded pending map: overflow expires the oldest entry.
        assertTrue(observer.observeOutermostPredictedBlock(10, 1000L, 20, false));
        assertTrue(observer.observeOutermostPredictedBlock(11, 1100L, 21, false));
        assertTrue(observer.observeOutermostPredictedBlock(12, 1200L, 22, false));
        assertTrue(observer.observeOutermostPredictedBlock(13, 1300L, 23, false));
        assertTrue(observer.observeOutermostPredictedBlock(14, 1400L, 24, false));
        assertEquals(4, observer.pendingCount());
        assertEquals(2, observer.expiredCount());

        observer.reset();
        assertEquals(0, observer.pendingCount());
        assertTrue(observer.observeOutermostPredictedBlock(1, 100L, 11, false));
    }

    @Test
    void observersEnforceOwnerThread()
    {
        ClientMovementObserver movement = new ClientMovementObserver(value -> { });
        ClientStatusObserver status = new ClientStatusObserver(value -> { });
        ClientPredictionObserver prediction = new ClientPredictionObserver(value -> { });

        Throwable movementFailure = runOffThread(
            () -> movement.observe(0, 0, 0, 0, 0, 0, false, false, false, false, false));
        assertInstanceOf(IllegalStateException.class, movementFailure);
        Throwable statusFailure = runOffThread(
            () -> status.observe(0, OwnedBytes.EMPTY, OwnedBytes.EMPTY));
        assertInstanceOf(IllegalStateException.class, statusFailure);
        Throwable predictionFailure = runOffThread(
            () -> prediction.observeOutermostPredictedBlock(1, 0L, 1, false));
        assertInstanceOf(IllegalStateException.class, predictionFailure);
        assertThrows(IllegalArgumentException.class,
            () -> new ClientPredictionObserver(value -> { }, Thread.currentThread(), 0, 1));
        assertThrows(IllegalArgumentException.class,
            () -> new ClientPredictionObserver(value -> { }, Thread.currentThread(), 1, 0));
    }

    private static Throwable runOffThread(ThrowingRunnable action)
    {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try
            {
                action.run();
            }
            catch (Throwable t)
            {
                failure.set(t);
            }
        }, "observer-test-off-thread");
        thread.start();
        try
        {
            thread.join(5_000);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        return failure.get();
    }

    @FunctionalInterface
    private interface ThrowingRunnable
    {
        void run() throws Exception;
    }
}
