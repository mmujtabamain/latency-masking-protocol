package com.mmujtabamain.lmpmc.capture;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class CaptureMiddlewareTest
{
    @Test
    void enableDisableGatesCapture() throws Exception
    {
        List<Long> received = new ArrayList<>();
        try (CaptureMiddleware middleware = new CaptureMiddleware(
                snapshot -> {
                    synchronized (received)
                    {
                        received.add(snapshot.sequence());
                    }
                }, 16, "test-capture-toggle", false
        ))
        {
            ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
            assertFalse(middleware.isEnabled());

            assertFalse(middleware.capture(tap, CaptureTestSupport.generic(tap, 1)));
            assertFalse(middleware.capture(tap, CaptureTestSupport.generic(tap, 2)));
            Thread.sleep(30);
            assertTrue(CaptureTestSupport.copy(received).isEmpty());

            middleware.setEnabled(true);
            assertTrue(middleware.isEnabled());
            assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, 3)));
            CaptureTestSupport.await(() -> CaptureTestSupport.copy(received).size() == 1, "enabled capture");
            assertEquals(List.of(3L), CaptureTestSupport.copy(received));

            middleware.setEnabled(false);
            assertFalse(middleware.capture(tap, CaptureTestSupport.generic(tap, 4)));
            Thread.sleep(30);
            assertEquals(List.of(3L), CaptureTestSupport.copy(received));
        }
    }

    @Test
    void attachDetachReleasesTapsAcrossRepeatedJoins() throws Exception
    {
        AtomicLong delivered = new AtomicLong();
        CaptureMiddleware middleware = new CaptureMiddleware(
                snapshot -> delivered.incrementAndGet(),
                16, "test-capture-lifecycle", true
        );
        try
        {
            Thread worker = middleware.workerThread();
            Set<Long> ids = new HashSet<>();
            long previousId = 0;
            for (int i = 0; i < 100; i++)
            {
                ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
                assertTrue(tap.connectionId() > previousId);
                previousId = tap.connectionId();
                ids.add(tap.connectionId());
                assertEquals(1, middleware.activeConnections());
                assertTrue(tap.capturesOutbound());
                assertFalse(tap.capturesInbound());

                assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, 1)));
                final ConnectionTap monitored = tap;
                CaptureTestSupport.await(() -> monitored.deliveredCount() == 1, "tap delivery");

                middleware.detach(tap);
                assertEquals(0, middleware.activeConnections());
                assertTrue(tap.isClosed());
                assertFalse(middleware.capture(tap, CaptureTestSupport.generic(tap, 2)));
            }
            assertEquals(100, ids.size());
            assertTrue(middleware.workerThread() == worker);
            assertTrue(worker.isAlive());
            CaptureTestSupport.await(() -> delivered.get() == 100, "all lifecycle deliveries");
        }
        finally
        {
            middleware.close();
        }
    }

    @Test
    void detachDropsPendingSnapshotsAndStopsDelivery() throws Exception
    {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Long> received = new ArrayList<>();
        CaptureMiddleware middleware = new CaptureMiddleware(
                snapshot -> {
                    synchronized (received)
                    {
                        received.add(snapshot.sequence());
                    }
                    if (snapshot.sequence() == 1)
                    {
                        entered.countDown();
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    }
                }, 8, "test-capture-detach", true
        );
        try
        {
            ConnectionTap tap = middleware.attach(CaptureMask.OUTBOUND);
            assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, 1)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 2; i <= 4; i++)
                assertTrue(middleware.capture(tap, CaptureTestSupport.generic(tap, i)));

            middleware.detach(tap);
            assertEquals(3, tap.droppedCount());
            assertTrue(tap.isClosed());
            release.countDown();
            Thread.sleep(50);
            assertEquals(List.of(1L), CaptureTestSupport.copy(received));
        }
        finally
        {
            release.countDown();
            middleware.close();
        }
    }
}
