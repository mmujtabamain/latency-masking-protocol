package com.mmujtabamain.lmpmc.capture;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class ServerCaptureSessionTest
{
    @Test
    void joinBindsPlayerIdentityAndCapturesBothDirectionsInOrder() throws Exception
    {
        List<PacketSnapshot> sunk = new ArrayList<>();
        Thread[] sinkThread = new Thread[1];
        ServerCaptureSession session = new ServerCaptureSession(
                Thread.currentThread(), 32, 64,
                "test-server-capture-both", snapshot -> {
            synchronized (sunk)
            {
                sunk.add(snapshot);
            }
            sinkThread[0] = Thread.currentThread();
        }
        );
        try
        {
            PlayerIdentity alice = new PlayerIdentity(11L, "alice-uuid");
            CaptureBinding binding = session.attach(CaptureMask.BOTH, alice);
            assertNotNull(binding);
            assertEquals(alice, binding.playerIdentity());
            assertTrue(binding.tap().capturesInbound());
            assertTrue(binding.tap().capturesOutbound());
            assertEquals(1, session.activeConnections());

            long connId = binding.connectionId();
            assertTrue(session.middleware().capture(
                    binding.tap(),
                    new PacketSnapshot.Generic(
                            alice, connId, binding.tap().nextSequence(),
                            WireFlow.SERVERBOUND, "test:inbound"
                    )
            ));
            assertTrue(session.middleware().capture(
                    binding.tap(),
                    new PacketSnapshot.Generic(
                            alice, connId, binding.tap().nextSequence(),
                            WireFlow.CLIENTBOUND, "test:outbound"
                    )
            ));
            assertTrue(session.middleware().capture(
                    binding.tap(),
                    new PacketSnapshot.Generic(
                            alice, connId, binding.tap().nextSequence(),
                            WireFlow.CLIENTBOUND, "test:outbound-2"
                    )
            ));

            CaptureTestSupport.await(() -> session.intake().pendingCount() == 3, "server intake enqueue");
            assertEquals(2, session.drain(2));
            assertEquals(1, session.intake().pendingCount());
            assertEquals(1, session.drain(1));
            assertEquals(0, session.intake().pendingCount());

            synchronized (sunk)
            {
                assertEquals(3, sunk.size());
                assertEquals(List.of(1L, 2L, 3L), sunk.stream().map(PacketSnapshot::sequence).toList());
                assertEquals(WireFlow.SERVERBOUND, sunk.get(0).flow());
                assertEquals(WireFlow.CLIENTBOUND, sunk.get(1).flow());
                assertEquals(WireFlow.CLIENTBOUND, sunk.get(2).flow());
                assertEquals(alice, sunk.get(0).playerIdentity());
                assertEquals(connId, sunk.get(1).connectionId());
            }
            assertSame(Thread.currentThread(), sinkThread[0]);

            assertTrue(session.detach(binding));
            assertEquals(0, session.activeConnections());
            assertTrue(binding.tap().isClosed());
            assertFalse(session.middleware().capture(
                    binding.tap(), new PacketSnapshot.Generic(
                            alice, connId, binding.tap().nextSequence(), WireFlow.SERVERBOUND, "test:closed")
            ));
        }
        finally
        {
            session.close();
        }
    }

    @Test
    void perPlayerBindingsStayIndependentAndDetachCleansOnlyOwnBinding() throws Exception
    {
        List<PacketSnapshot> sunk = new ArrayList<>();
        ServerCaptureSession session = new ServerCaptureSession(
                Thread.currentThread(), 16, 32,
                "test-server-players", snapshot -> {
            synchronized (sunk)
            {
                sunk.add(snapshot);
            }
        }
        );
        try
        {
            PlayerIdentity alice = new PlayerIdentity(1L, "uuid-a");
            PlayerIdentity bob = new PlayerIdentity(2L, "uuid-b");
            CaptureBinding a = session.attach(CaptureMask.BOTH, alice);
            CaptureBinding b = session.attach(CaptureMask.BOTH, bob);
            assertTrue(a.connectionId() < b.connectionId());
            assertEquals(2, session.activeConnections());

            assertTrue(session.middleware().capture(
                    a.tap(), new PacketSnapshot.Generic(
                            alice,
                            a.connectionId(), a.tap().nextSequence(), WireFlow.SERVERBOUND, "a"
                    )
            ));
            assertTrue(session.middleware().capture(
                    b.tap(), new PacketSnapshot.Generic(
                            bob,
                            b.connectionId(), b.tap().nextSequence(), WireFlow.CLIENTBOUND, "b"
                    )
            ));
            CaptureTestSupport.await(() -> session.intake().pendingCount() == 2, "two players queued");
            assertEquals(2, session.drain(8));

            synchronized (sunk)
            {
                assertEquals(alice, sunk.get(0).playerIdentity());
                assertEquals(bob, sunk.get(1).playerIdentity());
                assertEquals(a.connectionId(), sunk.get(0).connectionId());
                assertEquals(b.connectionId(), sunk.get(1).connectionId());
            }

            assertTrue(session.detach(a));
            assertEquals(1, session.activeConnections());
            assertTrue(a.tap().isClosed());
            assertFalse(b.tap().isClosed());
            assertTrue(session.middleware().capture(
                    b.tap(), new PacketSnapshot.Generic(
                            bob,
                            b.connectionId(), b.tap().nextSequence(), WireFlow.SERVERBOUND, "b-after-a"
                    )
            ));
            assertFalse(session.middleware().capture(
                    a.tap(), new PacketSnapshot.Generic(
                            alice,
                            a.connectionId(), a.tap().nextSequence(), WireFlow.SERVERBOUND, "a-after"
                    )
            ));
        }
        finally
        {
            session.close();
        }
    }

    @Test
    void ownerThreadDrainIsEnforcedAndOffThreadDoesNotConsume() throws Exception
    {
        List<PacketSnapshot> sunk = new ArrayList<>();
        ServerCaptureSession session = new ServerCaptureSession(
                Thread.currentThread(), 8, 16,
                "test-server-owner", snapshot -> {
            synchronized (sunk)
            {
                sunk.add(snapshot);
            }
        }
        );
        try
        {
            PlayerIdentity player = new PlayerIdentity(5L, "uuid-owner");
            CaptureBinding binding = session.attach(CaptureMask.BOTH, player);
            assertTrue(session.middleware().capture(
                    binding.tap(), new PacketSnapshot.Generic(
                            player,
                            binding.connectionId(), binding.tap().nextSequence(), WireFlow.SERVERBOUND, "one"
                    )
            ));
            CaptureTestSupport.await(() -> session.intake().pendingCount() == 1, "queued");

            Throwable failure = CaptureTestSupport.runOffThread(() -> session.drain(1));
            assertInstanceOf(IllegalStateException.class, failure);
            assertEquals(1, session.intake().pendingCount());
            assertTrue(sunk.isEmpty());

            assertEquals(1, session.drain(1));
            assertEquals(1, sunk.size());
            assertEquals(0, session.intake().errorCount());
        }
        finally
        {
            session.close();
        }
    }

    @Test
    void boundedOwnerIntakeDropsOnOverflowAndCountsErrors() throws Exception
    {
        ServerCaptureSession session = new ServerCaptureSession(
                Thread.currentThread(), 32, 2,
                "test-server-overflow", snapshot -> {
            if (snapshot.sequence() == 2L) throw new IllegalStateException("sink failure");
        }
        );
        try
        {
            PlayerIdentity player = new PlayerIdentity(7L, "uuid-overflow");
            CaptureBinding binding = session.attach(CaptureMask.BOTH, player);
            for (int i = 0; i < 8; i++)
            {
                assertTrue(session.middleware().capture(
                        binding.tap(), new PacketSnapshot.Generic(
                                player, binding.connectionId(), binding.tap().nextSequence(),
                                WireFlow.SERVERBOUND, "packet-" + i
                        )
                ));
            }
            CaptureTestSupport.await(
                    () -> binding.tap().deliveredCount() == 8,
                    "worker fed bounded intake"
            );
            assertEquals(2, session.intake().pendingCount());
            assertEquals(6, session.intake().droppedCount());
            assertEquals(0, binding.tap().droppedCount());

            binding.tap().recordCaptureError();
            assertEquals(1, binding.tap().errorCount());

            assertEquals(2, session.drain(10));
            assertEquals(1, session.pump().errorCount());
            assertEquals(0, session.intake().pendingCount());
        }
        finally
        {
            session.close();
        }
    }

    @Test
    void sinkExceptionIsIsolatedOnOwnerThread()
    {
        List<Long> sunk = new ArrayList<>();
        ServerCaptureSession session = new ServerCaptureSession(
                Thread.currentThread(), 8, 16,
                "test-server-sink-error", snapshot -> {
            sunk.add(snapshot.sequence());
            if (snapshot.sequence() == 2L) throw new RuntimeException("boom");
        }
        );
        try
        {
            PlayerIdentity player = new PlayerIdentity(8L, "uuid-sink");
            CaptureBinding binding = session.attach(CaptureMask.BOTH, player);
            for (int i = 1; i <= 4; i++)
                assertTrue(session.intake().offer(new PacketSnapshot.Generic(
                        player,
                        binding.connectionId(), i, WireFlow.SERVERBOUND, "p"
                )));

            assertEquals(4, session.drain(8));
            assertEquals(List.of(1L, 2L, 3L, 4L), sunk);
            assertEquals(1, session.pump().errorCount());
            assertEquals(0, session.intake().errorCount());
        }
        finally
        {
            session.close();
        }
    }

    @Test
    void repeatedStartStopClosesWorkerAndLeavesNoBindings()
    {
        for (int run = 0; run < 4; run++)
        {
            AtomicLong delivered = new AtomicLong();
            ServerCaptureSession session = new ServerCaptureSession(
                    Thread.currentThread(), 8, 16,
                    "test-server-run-" + run, snapshot -> delivered.incrementAndGet()
            );
            Thread worker = session.middleware().workerThread();
            assertTrue(worker.isAlive());
            PlayerIdentity player = new PlayerIdentity(100L + run, "uuid-" + run);
            CaptureBinding binding = session.attach(CaptureMask.BOTH, player);
            assertEquals(1, session.activeConnections());
            assertTrue(session.middleware().capture(
                    binding.tap(), new PacketSnapshot.Generic(
                            player,
                            binding.connectionId(), binding.tap().nextSequence(), WireFlow.SERVERBOUND, "run"
                    )
            ));
            CaptureTestSupport.await(() -> session.intake().pendingCount() == 1, "run queued");
            assertEquals(1, session.drain(8));
            assertEquals(1, delivered.get());

            session.close();
            assertTrue(session.isClosed());
            assertFalse(worker.isAlive());
            assertEquals(0, session.activeConnections());
            assertNull(session.attach(CaptureMask.BOTH, player));
            assertFalse(session.middleware().capture(
                    binding.tap(), new PacketSnapshot.Generic(
                            player,
                            binding.connectionId(), binding.tap().nextSequence(), WireFlow.SERVERBOUND, "after"
                    )
            ));
            assertTrue(binding.tap().isClosed());
        }
    }
}
