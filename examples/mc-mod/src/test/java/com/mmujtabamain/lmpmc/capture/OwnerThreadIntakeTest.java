package com.mmujtabamain.lmpmc.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OwnerThreadIntakeTest
{
    @Test
    void workerOnlyEnqueuesAndOwnerThreadDrainsInOrder() throws Exception
    {
        OwnerThreadIntake intake = new OwnerThreadIntake(64);
        Thread owner = Thread.currentThread();
        AtomicReference<Thread> handlerThread = new AtomicReference<>();
        try (CaptureMiddleware middleware = new CaptureMiddleware(snapshot -> {
            handlerThread.set(Thread.currentThread());
            assertTrue(intake.offer(snapshot));
        }, 64, "test-owner-worker", true))
        {
            ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
            for (int i = 1; i <= 20; i++)
                assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, i)));

            CaptureTestSupport.await(() -> intake.pendingCount() == 20, "owner intake enqueue");
            assertTrue(handlerThread.get() != owner);
            assertEquals(20, intake.pendingCount());
            assertEquals(0, intake.processedCount());

            Throwable offThread = CaptureTestSupport.runOffThread(() -> intake.drain(1, snapshot -> { }));
            assertInstanceOf(IllegalStateException.class, offThread);
            assertEquals(20, intake.pendingCount());

            List<Long> drained = new ArrayList<>();
            Thread[] sinkThread = new Thread[1];
            int count = intake.drainAll(snapshot -> {
                sinkThread[0] = Thread.currentThread();
                drained.add(snapshot.sequence());
            });
            assertEquals(20, count);
            assertEquals(20, drained.size());
            for (int i = 0; i < 20; i++) assertEquals(i + 1, drained.get(i));
            assertSame(owner, sinkThread[0]);
            assertEquals(0, intake.pendingCount());
            assertEquals(20, intake.processedCount());
            assertEquals(20, intake.offeredCount());
            assertEquals(0, intake.errorCount());
        }
    }

    @Test
    void ownerIntakeOverflowIsBoundedAndCounted() 
    {
        OwnerThreadIntake intake = new OwnerThreadIntake(2);
        assertTrue(intake.offer(new PacketSnapshot.Generic(1, 1, WireFlow.SERVERBOUND, "test")));
        assertTrue(intake.offer(new PacketSnapshot.Generic(1, 2, WireFlow.SERVERBOUND, "test")));
        assertFalse(intake.offer(new PacketSnapshot.Generic(1, 3, WireFlow.SERVERBOUND, "test")));
        assertEquals(2, intake.pendingCount());
        assertEquals(1, intake.droppedCount());
        assertEquals(2, intake.drainAll(snapshot -> { }));
        assertEquals(0, intake.pendingCount());
    }

    @Test
    void ownerDrainIsolatesSinkExceptions() 
    {
        OwnerThreadIntake intake = new OwnerThreadIntake(8);
        for (int i = 1; i <= 4; i++)
            intake.offer(new PacketSnapshot.Generic(1, i, WireFlow.SERVERBOUND, "test"));

        List<Long> seen = new ArrayList<>();
        int count = intake.drainAll(snapshot -> {
            seen.add(snapshot.sequence());
            if (snapshot.sequence() == 2) throw new RuntimeException("sink failed");
        });

        assertEquals(4, count);
        assertEquals(List.of(1L, 2L, 3L, 4L), seen);
        assertEquals(1, intake.errorCount());
        assertEquals(4, intake.processedCount());
    }

    @Test
    void policyGatesRunOnOwnerThreadAndKeepDuplicatesOutOfSink() 
    {
        OwnerThreadIntake intake = new OwnerThreadIntake(16);
        Thread owner = Thread.currentThread();
        List<Long> preHandled = new ArrayList<>();
        List<Long> sunk = new ArrayList<>();
        AtomicReference<Thread> gateThread = new AtomicReference<>();
        OwnerThreadCapturePump pump = new OwnerThreadCapturePump(intake,
            snapshot -> snapshot.sequence() % 2 == 0,
            snapshot -> {
                gateThread.set(Thread.currentThread());
                preHandled.add(snapshot.sequence());
            },
            snapshot -> {
                assertSame(owner, Thread.currentThread());
                sunk.add(snapshot.sequence());
            });
        for (int i = 1; i <= 4; i++)
            intake.offer(new PacketSnapshot.Generic(1, i, WireFlow.SERVERBOUND, "test"));

        Throwable offThread = CaptureTestSupport.runOffThread(() -> pump.drain(1));
        assertInstanceOf(IllegalStateException.class, offThread);

        int drained = pump.drain(16);
        assertEquals(4, drained);
        assertSame(owner, gateThread.get());
        assertEquals(List.of(1L, 3L), preHandled);
        assertEquals(List.of(1L, 3L), sunk);
        assertEquals(2, pump.duplicateCount());
        assertEquals(0, pump.errorCount());
    }
}
