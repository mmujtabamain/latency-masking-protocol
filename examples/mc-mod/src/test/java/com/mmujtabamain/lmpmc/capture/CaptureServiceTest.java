package com.mmujtabamain.lmpmc.capture;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CaptureServiceTest
{
    @Test
    void workerPreservesSnapshotOrderPerConnection() throws Exception
    {
        List<PacketSnapshot> received = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(50);
        try (CaptureMiddleware middleware = new CaptureMiddleware(
                snapshot -> {
                    synchronized (received)
                    {
                        received.add(snapshot);
                    }
                    done.countDown();
                }, 128, "test-capture-order", true
        ))
        {
            ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
            for (int i = 1; i <= 50; i++)
                assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, WireFlow.SERVERBOUND)));

            assertTrue(done.await(5, TimeUnit.SECONDS));
            synchronized (received)
            {
                assertEquals(50, received.size());
                for (int i = 0; i < 50; i++)
                {
                    assertEquals(i + 1, received.get(i).sequence());
                    assertEquals(tap.connectionId(), received.get(i).connectionId());
                }
            }
            assertEquals(50, tap.deliveredCount());
        }
    }

    @Test
    void queueOverflowDropsSnapshotsAndCountsGapsWithoutBlocking() throws Exception
    {
        CountDownLatch enteredHandler = new CountDownLatch(1);
        CountDownLatch releaseHandler = new CountDownLatch(1);
        List<Long> received = new ArrayList<>();
        CountDownLatch done = new CountDownLatch(5);
        try (CaptureMiddleware middleware = new CaptureMiddleware(
                snapshot -> {
                    synchronized (received)
                    {
                        received.add(snapshot.sequence());
                    }
                    if (snapshot.sequence() == 1)
                    {
                        enteredHandler.countDown();
                        assertTrue(releaseHandler.await(5, TimeUnit.SECONDS));
                    }
                    done.countDown();
                }, 4, "test-capture-overflow", true
        ))
        {
            ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
            assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, 1)));
            assertTrue(enteredHandler.await(5, TimeUnit.SECONDS));

            for (int i = 2; i <= 5; i++)
                assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, i)));

            long start = System.nanoTime();
            for (int i = 6; i <= 8; i++)
                assertFalse(middleware.capture(tap, CaptureTestSupport.generic(tap, i)));
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsedMillis < 1_000, "overflow must not block the hook");

            assertEquals(3, tap.droppedCount());
            assertEquals(3, tap.stats().dropped());
            assertEquals(5, tap.capturedCount());

            releaseHandler.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
            synchronized (received)
            {
                assertEquals(List.of(1L, 2L, 3L, 4L, 5L), received);
            }
            assertEquals(5, tap.deliveredCount());
        }
    }

    @Test
    void exceptionInOneSnapshotIsIsolatedAndOrderContinues() throws Exception
    {
        List<Long> received = new ArrayList<>();
        AtomicInteger failures = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(5);
        try (CaptureMiddleware middleware = new CaptureMiddleware(
                snapshot -> {
                    synchronized (received)
                    {
                        received.add(snapshot.sequence());
                    }
                    done.countDown();
                    if (snapshot.sequence() == 2)
                    {
                        failures.incrementAndGet();
                        throw new IllegalStateException("boom");
                    }
                }, 16, "test-capture-errors", true
        ))
        {
            ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
            for (int i = 1; i <= 5; i++)
                assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, i)));

            CaptureTestSupport.await(() -> CaptureTestSupport.copy(received).size() == 5, "five deliveries");
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(1, failures.get());
            assertEquals(4, tap.deliveredCount());
            assertEquals(1, tap.errorCount());
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L), CaptureTestSupport.copy(received));

            assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, 6)));
            CaptureTestSupport.await(() -> CaptureTestSupport.copy(received).size() == 6, "worker continues");
        }
    }

    @Test
    void captureRunsOnDedicatedWorkerNotHookThread() throws Exception
    {
        CountDownLatch done = new CountDownLatch(1);
        Thread[] seen = new Thread[1];
        try (CaptureMiddleware middleware = new CaptureMiddleware(
                snapshot -> {
                    seen[0] = Thread.currentThread();
                    done.countDown();
                }, 8, "test-capture-thread", true
        ))
        {
            ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
            assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, 1)));
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue(seen[0] != Thread.currentThread());
            assertEquals("test-capture-thread", seen[0].getName());
        }
    }
}
