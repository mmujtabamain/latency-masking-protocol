package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.natives.LmpConfig;
import com.mmujtabamain.lmpmc.natives.NativeLmp;
import com.mmujtabamain.lmpmc.natives.NativeLoader;
import com.mmujtabamain.lmpmc.peer.PeerEvent;
import com.mmujtabamain.lmpmc.peer.PeerTransport;
import com.mmujtabamain.lmpmc.preview.PreviewClock;
import com.mmujtabamain.lmpmc.preview.PacketId;
import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewElements.Hand;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.StatusState;
import com.mmujtabamain.lmpmc.preview.PreviewPolicy;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class LmpSessionWiringTest
{
    private static final int PEER_IPV4 = 0x7f000001;

    @BeforeAll
    static void requireNative()
    {
        Assumptions.assumeTrue(
                NativeLoader.isAvailable(),
                () -> "native library not staged: " + NativeLoader.failureReason()
        );
    }

    @Test
    void clientSessionFailsClosedWithoutPeerPortAndCleansUpRepeatedStarts()
    {
        MutableClock clock = new MutableClock();
        TestEnvironment environment = new TestEnvironment();
        FakeNetwork network = new FakeNetwork();
        FakeTransport noListen = new FakeTransport(network, 0);
        LmpClientSession failed = new LmpClientSession(
                LmpConfig.defaults(),
                NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, environment, clock,
                new RecordingUpstream(), () -> noListen
        );
        assertFalse(failed.start(0, 1_000L));
        assertFalse(failed.isActive());
        assertEquals(1, failed.peerPortFailures());
        assertTrue(noListen.isClosed());
        failed.close();
        assertFalse(failed.isActive());

        for (int i = 0; i < 10; i++)
        {
            int port = 43000 + i;
            FakeTransport transport = new FakeTransport(network, port);
            RecordingUpstream upstream = new RecordingUpstream();
            LmpClientSession session = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, environment, clock, upstream,
                    () -> transport
            );
            assertTrue(session.start(0, 1_000_000L + i));
            assertTrue(session.isActive());
            assertEquals(port, session.peerPort());
            assertEquals(1, upstream.upstreamRecords.size());
            assertEquals(3, upstream.upstreamRecords.get(0).channel);
            assertEquals(1, Byte.toUnsignedInt(upstream.upstreamRecords.get(0).record[0]));
            session.tick(1_001_000L + i);
            assertTrue(session.onObservation(
                    new CaptureObservation.Movement(
                            1, 2, 3, 4, 5, 6,
                            true, false, false, false, false
                    ), 1_002_000L + i
            ) == false);
            assertEquals(1, session.observationsDropped());
            session.close();
            assertFalse(session.isActive());
            assertTrue(transport.isClosed());
            session.close(); // idempotent
        }
    }

    @Test
    void endToEndClientServerSessionWiresPreviewApplyCoverageAndExpiry()
    {
        long now = 10_000_000L;
        MutableClock clock = new MutableClock();
        FakeNetwork network = new FakeNetwork();
        FakeTransport transportA = new FakeTransport(network, 40000);
        FakeTransport transportB = new FakeTransport(network, 40001);
        TestEnvironment envA = new TestEnvironment();
        TestEnvironment envB = new TestEnvironment();
        envB.addRemotePlayer(
                101, 501, new MovementState(1, 64, 2, 10, 5, 15, 1),
                new StatusState(
                        0, EncodedStack.ofPreview(new byte[]{0}),
                        EncodedStack.ofPreview(new byte[]{0})
                )
        );
        envB.setConfirmedBlock(100L, 10);

        LmpClientSession[] clients = new LmpClientSession[2];
        final boolean[] allowServerSink = {false};

        LmpServerSession.OutboundSink sink = (connId, channel, record) ->
        {
            if (!allowServerSink[0]) return false;
            LmpClientSession target = connId == 1 ? clients[0] : connId == 2 ? clients[1] : null;
            if (target == null) return false;
            target.onUpstreamRecord(channel, record, now);
            return true;
        };
        LmpServerSession server = new LmpServerSession(LmpConfig.defaults(), 77L, sink);
        try
        {
            int connA = server.connect(101, "uuid-a", PEER_IPV4, 40000, now);
            int connB = server.connect(102, "uuid-b", PEER_IPV4, 40001, now);
            assertTrue(connA > 0 && connB > 0);
            assertFalse(server.connect(101, "uuid-a2", PEER_IPV4, 0, now) > 0);

            LmpClientSession.UpstreamSender senderA = new LmpClientSession.UpstreamSender()
            {
                @Override
                public boolean sendUpstream(int channel, byte[] record)
                {
                    server.receiveLmp(connA, channel, record, now);
                    return true;
                }

                @Override
                public boolean sendSeq(int stream, long sequence, byte[] element)
                {
                    server.receiveSeq(connA, stream, sequence);
                    return true;
                }
            };
            LmpClientSession.UpstreamSender senderB = new LmpClientSession.UpstreamSender()
            {
                @Override
                public boolean sendUpstream(int channel, byte[] record)
                {
                    server.receiveLmp(connB, channel, record, now);
                    return true;
                }

                @Override
                public boolean sendSeq(int stream, long sequence, byte[] element)
                {
                    server.receiveSeq(connB, stream, sequence);
                    return true;
                }
            };
            LmpClientSession a = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, envA, clock, senderA,
                    () -> transportA
            );
            LmpClientSession b = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, envB, clock, senderB,
                    () -> transportB
            );
            clients[0] = a;
            clients[1] = b;
            allowServerSink[0] = true;
            assertTrue(a.start(0, now));
            assertTrue(b.start(0, now));
            assertEquals(1L, a.core().state()[NativeLmp.CS_WELCOMED]);
            assertEquals(1L, b.core().state()[NativeLmp.CS_WELCOMED]);
            assertEquals(3, a.core().streams().size());

            // Activity before a subscription has no verdict for the new subscriber.
            // It must never be replayed alongside the first live event.
            assertFalse(a.onObservation(CaptureObservation.Action.PUNCH, now));
            assertEquals(0, server.seqRecords());

            // Tracking interest in both directions -> deterministic mesh introduction/grant.
            server.onAddEntity(101, 102, now);
            server.onAddEntity(102, 101, now);
            assertEquals(2, server.interestCount());
            for (int i = 0; i < 30; i++)
            {
                long step = now + i * 10_000L;
                server.tick(step);
                a.tick(step);
                b.tick(step);
                if (a.core().links().stream().anyMatch(row -> row.ready())
                    && b.core().links().stream().anyMatch(row -> row.ready())
                    && !a.core().grants().isEmpty() && !b.core().grants().isEmpty())
                {
                    break;
                }
            }
            assertTrue(!a.core().grants().isEmpty());
            assertTrue(a.core().links().stream().anyMatch(row -> row.ready()));
            assertTrue(b.core().links().stream().anyMatch(row -> row.ready()));

            // Stream 1 movement: publisher A -> B preview applies directly, coverage restores.
            CaptureObservation.Movement movement = new CaptureObservation.Movement(
                    1.5, 64.5, 2.5,
                    20, 6, 25, true, true, false, false, false
            );
            assertTrue(a.onObservation(movement, now + 100_000L));
            b.tick(now + 100_001L);
            assertEquals(1, envB.appliedMovement.size());
            assertEquals(1.5, envB.displayMovement.get(501).x());
            server.tick(now + 100_002L);
            // Coverage is independent of the delayed packet verdict.
            assertEquals(1.5, envB.displayMovement.get(501).x());
            b.policy().onVerdict(new PacketId(101, 1, 1), OwnedBytes.EMPTY);
            assertEquals(
                    new MovementState(1, 64, 2, 10, 5, 15, 1),
                    envB.displayMovement.get(501)
            );
            assertTrue(envB.restoredMovement.size() >= 1);

            // A server pose precedes native coverage on the game connection. Duplicate
            // markers and the subsequent native checkpoint must leave the accepted pose intact.
            assertTrue(a.onObservation(movement, now + 120_000L));
            b.tick(now + 120_001L);
            assertEquals(2, b.policy().overlay().activeMovementSequence(501));
            assertFalse(server.receiveSeq(connA, 1, 1));
            assertFalse(server.receiveSeq(connA, 1, 2));
            int restores = envB.restoredMovement.size();
            b.policy().onVerdict(new PacketId(101, 1, 2), new OwnedBytes(movement.encodeElement()).digest());
            assertFalse(b.policy().overlay().hasActiveMovement(501));
            server.tick(now + 120_002L);
            assertEquals(restores, envB.restoredMovement.size());
            assertEquals(1.5, envB.displayMovement.get(501).x());

            // Stream 3 block: literal preview applies, authoritative coverage restores confirmed.
            CaptureObservation.PredictedBlock block = new CaptureObservation.PredictedBlock(
                    100L, 20,
                    1
            );
            assertTrue(a.onObservation(block, now + 200_000L));
            b.tick(now + 200_001L);
            assertEquals(20, envB.displayBlocks.get(100L));
            server.tick(now + 200_002L);
            b.policy().onVerdict(new PacketId(101, 3, 1), OwnedBytes.EMPTY);
            assertEquals(10, envB.displayBlocks.get(100L));

            // Stream 4 status: applies, then expires via the policy clock without coverage.
            CaptureObservation.Status status = new CaptureObservation.Status(
                    1,
                    new OwnedBytes(new byte[]{1, 2}), new OwnedBytes(new byte[]{0})
            );
            assertTrue(a.onObservation(status, now + 300_000L));
            b.tick(now + 300_001L);
            assertEquals(1, b.policy().pendingPackets());
            assertEquals(1, envB.displayLivingFlags.get(501));
            assertTrue(envB.appliedHands.size() >= 1);
            clock.advance(PreviewPolicy.DEFAULT_PREVIEW_TTL_MILLIS + 1);
            b.tick(now + 6_000_000L);
            assertEquals(0, envB.displayLivingFlags.get(501));
            assertTrue(envB.restoredHands.size() >= 1);

            // Invalid stream 2-seq is counted and ignored, and disconnect cleanup leaves no leaks.
            server.receiveSeq(connA, NativeLmp.OPERATION_STREAM, 9);
            assertTrue(server.invalidRecords() >= 1);
            server.disconnectByEntity(101, now + 7_000_000L);
            server.disconnectByEntity(102, now + 7_000_000L);
            assertEquals(0, server.connectionCount());
            assertEquals(0, server.interestCount());
            assertEquals(0L, server.core().state()[NativeLmp.SS_SESSION_COUNT]);
            a.close();
            b.close();
            server.close();
            assertTrue(server.isClosed());
        }
        finally
        {
            closeSafely(clients, server);
        }
    }

    @Test
    void liveToggleDisablesRestoresPreviewsAndPeerLinksAndReenablesWithoutRejoin()
    {
        long now = 20_000_000L;
        MutableClock clock = new MutableClock();
        FakeNetwork network = new FakeNetwork();
        FakeTransport transportA = new FakeTransport(network, 41000);
        FakeTransport transportB = new FakeTransport(network, 41001);
        TestEnvironment envA = new TestEnvironment();
        TestEnvironment envB = new TestEnvironment();
        envB.addRemotePlayer(
                101, 501,
                new MovementState(1, 64, 2, 10, 5, 15, 1),
                new StatusState(
                        0, EncodedStack.ofPreview(new byte[]{0}),
                        EncodedStack.ofPreview(new byte[]{0})
                )
        );

        LmpClientSession[] clients = new LmpClientSession[2];
        final boolean[] allowServerSink = {true};
        LmpServerSession.OutboundSink sink = (connId, channel, record) ->
        {
            if (!allowServerSink[0]) return false;
            LmpClientSession target = connId == 1 ? clients[0] : connId == 2 ? clients[1] : null;
            if (target == null) return false;
            target.onUpstreamRecord(channel, record, now);
            return true;
        };
        LmpServerSession server = new LmpServerSession(LmpConfig.defaults(), 78L, sink);
        final int[] nextPortB = {41011};
        ArrayDeque<FakeTransport> pendingB = new ArrayDeque<>();
        pendingB.add(transportB);
        Supplier<PeerTransport> factoryB = () ->
        {
            FakeTransport existing = pendingB.poll();
            return existing != null ? existing : new FakeTransport(network, nextPortB[0]++);
        };
        try
        {
            int connA = server.connect(101, "uuid-a", PEER_IPV4, 41000, now);
            int connB = server.connect(102, "uuid-b", PEER_IPV4, 41001, now);
            assertTrue(connA > 0 && connB > 0);
            LmpClientSession.UpstreamSender senderA = new LmpClientSession.UpstreamSender()
            {
                @Override
                public boolean sendUpstream(int channel, byte[] record)
                {
                    server.receiveLmp(connA, channel, record, now);
                    return true;
                }

                @Override
                public boolean sendSeq(int stream, long sequence, byte[] element)
                {
                    server.receiveSeq(connA, stream, sequence);
                    return true;
                }
            };
            LmpClientSession.UpstreamSender senderB = new LmpClientSession.UpstreamSender()
            {
                @Override
                public boolean sendUpstream(int channel, byte[] record)
                {
                    server.receiveLmp(connB, channel, record, now);
                    return true;
                }

                @Override
                public boolean sendSeq(int stream, long sequence, byte[] element)
                {
                    server.receiveSeq(connB, stream, sequence);
                    return true;
                }
            };
            LmpClientSession a = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, envA, clock, senderA,
                    () -> transportA
            );
            LmpClientSession b = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, envB, clock, senderB, factoryB
            );
            clients[0] = a;
            clients[1] = b;
            assertTrue(a.start(0, now));
            assertTrue(b.start(0, now));
            server.onAddEntity(101, 102, now);
            server.onAddEntity(102, 101, now);
            for (int i = 0; i < 30; i++)
            {
                long step = now + i * 10_000L;
                server.tick(step);
                a.tick(step);
                b.tick(step);
                if (!a.core().grants().isEmpty() && !b.core().grants().isEmpty()
                    && a.core().links().stream().anyMatch(row -> row.ready())
                    && b.core().links().stream().anyMatch(row -> row.ready()))
                {
                    break;
                }
            }
            assertTrue(!b.core().grants().isEmpty());
            // Let the initial probe handshake finish so the server releases its introduction.
            for (int i = 0; i < 12; i++)
            {
                long step = now + 300_000L + i * 10_000L;
                server.tick(step);
                a.tick(step);
                b.tick(step);
            }

            CaptureObservation.Movement movement = new CaptureObservation.Movement(
                    1.5, 64.5,
                    2.5, 20, 6, 25, true, true, false, false, false
            );
            assertTrue(a.onObservation(movement, now + 400_000L));
            b.tick(now + 400_001L);
            assertEquals(1.5, envB.displayMovement.get(501).x());
            assertTrue(envB.appliedMovement.size() >= 1);

            long beforeRecords = b.upstreamRecords();
            assertTrue(b.setEnabled(false, now + 500_000L));
            assertFalse(b.isEnabled());
            assertNull(b.policy());
            assertTrue(transportB.isClosed());
            assertEquals(0, b.peerPort());
            assertEquals(0L, b.core().state()[NativeLmp.CS_MODE]);
            assertEquals(0L, b.core().state()[NativeLmp.CS_GRANT_COUNT]);
            assertEquals(
                    new MovementState(1, 64, 2, 10, 5, 15, 1),
                    envB.displayMovement.get(501)
            );
            assertTrue(envB.restoredMovement.size() >= 1);
            assertFalse(b.onObservation(movement, now + 510_000L));
            b.onUpstreamRecord(3, new byte[]{1, 0, 0, 0}, now + 511_000L);
            assertEquals(beforeRecords, b.upstreamRecords());
            assertTrue(b.upstreamIgnored() >= 1);

            // Peer links/listener are closed while off; a subsequent server tick clears grants.
            assertEquals(0, b.peerPort());
            server.tick(now + 520_000L);
            int finalConnB = connB;
            assertTrue(server.core().grants().stream().noneMatch(grant ->
                                                                         grant.publisherConn() == connA &&
                                                                         grant.subscriberConn() == finalConnB));
            // The remote side observes the closed peer link on its next tick.
            a.tick(now + 530_000L);

            assertTrue(b.setEnabled(true, now + 4_000_000L));
            assertTrue(b.isEnabled());
            assertNotNull(b.policy());
            assertTrue(b.peerPort() > 0);
            assertEquals(
                    NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH,
                    b.core().state()[NativeLmp.CS_MODE] & (NativeLmp.MODE_PEERS
                                                           | NativeLmp.MODE_MESH)
            );
            for (int i = 0; i < 30; i++)
            {
                long step = now + 4_100_000L + i * 10_000L;
                server.tick(step);
                a.tick(step);
                b.tick(step);
                if (!b.core().grants().isEmpty()
                    && a.core().links().stream().anyMatch(row -> row.ready())
                    && b.core().links().stream().anyMatch(row -> row.ready()))
                {
                    break;
                }
            }
            assertTrue(!b.core().grants().isEmpty());
            assertTrue(a.core().links().stream().anyMatch(row -> row.ready()));
            assertTrue(b.core().links().stream().anyMatch(row -> row.ready()));

            CaptureObservation.Movement movement2 = new CaptureObservation.Movement(
                    2.0, 64.0,
                    2.0, 15, 5, 20, true, false, false, false, false
            );
            assertTrue(a.onObservation(movement2, now + 4_500_000L));
            b.tick(now + 4_500_001L);
            assertEquals(2.0, envB.displayMovement.get(501).x());

            // Repeated toggles stay clean and never leak a listener.
            assertTrue(b.setEnabled(false, now + 4_600_000L));
            assertTrue(b.setEnabled(true, now + 4_700_000L));
            assertTrue(b.setEnabled(false, now + 4_800_000L));
            assertTrue(b.setEnabled(true, now + 4_900_000L));
            assertTrue(b.isEnabled());
            assertTrue(b.peerPort() > 0);
            a.close();
            b.close();
            server.close();
        }
        finally
        {
            closeSafely(clients, server);
        }
    }

    @Test
    void startDisabledSkipsPeerListenerAndEnablesOnDemand()
    {
        MutableClock clock = new MutableClock();
        TestEnvironment environment = new TestEnvironment();
        FakeNetwork network = new FakeNetwork();
        final int[] created = {0};
        Supplier<PeerTransport> factory = () ->
        {
            created[0]++;
            return new FakeTransport(network, 42000 + created[0]);
        };
        LmpClientSession session = new LmpClientSession(
                LmpConfig.defaults(),
                NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, environment, clock,
                new RecordingUpstream(), factory
        );
        assertTrue(session.start(0, 1_000L, false));
        assertTrue(session.isActive());
        assertFalse(session.isEnabled());
        assertNull(session.policy());
        assertEquals(0, session.peerPort());
        assertEquals(0, created[0], "disabled start must not open a peer listener");
        assertEquals(0L, session.core().state()[NativeLmp.CS_MODE]);

        assertTrue(session.setEnabled(true, 2_000L));
        assertTrue(session.isEnabled());
        assertNotNull(session.policy());
        assertTrue(session.peerPort() > 0);
        assertEquals(1, created[0]);
        session.close();
        assertFalse(session.isActive());
    }

    @Test
    void adaptiveModeGrantsPeerAfterMeasuredSavingWithServerDelay()
    {
        long now = 30_000_000L;
        MutableClock clock = new MutableClock();
        FakeNetwork network = new FakeNetwork();
        FakeTransport transportA = new FakeTransport(network, 43000);
        FakeTransport transportB = new FakeTransport(network, 43001);
        TestEnvironment envA = new TestEnvironment();
        TestEnvironment envB = new TestEnvironment();
        LmpClientSession[] clients = new LmpClientSession[2];
        final boolean[] allowServerSink = {false};
        LmpServerSession.OutboundSink sink = (connId, channel, record) ->
        {
            if (!allowServerSink[0]) return false;
            LmpClientSession target = connId == 1 ? clients[0] : connId == 2 ? clients[1] : null;
            if (target == null) return false;
            target.onUpstreamRecord(channel, record, now);
            return true;
        };
        LmpServerSession server = new LmpServerSession(LmpConfig.defaults(), 79L, sink);
        try
        {
            int connA = server.connect(101, "uuid-a", PEER_IPV4, 43000, now);
            int connB = server.connect(102, "uuid-b", PEER_IPV4, 43001, now);
            assertTrue(connA > 0 && connB > 0);
            server.applyTiming(1000, false);
            LmpClientSession.UpstreamSender senderA = new LmpClientSession.UpstreamSender()
            {
                @Override
                public boolean sendUpstream(int channel, byte[] record)
                {
                    server.receiveLmp(connA, channel, record, now);
                    return true;
                }

                @Override
                public boolean sendSeq(int stream, long sequence, byte[] element)
                {
                    server.receiveSeq(connA, stream, sequence);
                    return true;
                }
            };
            LmpClientSession.UpstreamSender senderB = new LmpClientSession.UpstreamSender()
            {
                @Override
                public boolean sendUpstream(int channel, byte[] record)
                {
                    server.receiveLmp(connB, channel, record, now);
                    return true;
                }

                @Override
                public boolean sendSeq(int stream, long sequence, byte[] element)
                {
                    server.receiveSeq(connB, stream, sequence);
                    return true;
                }
            };
            LmpClientSession a = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS, envA, clock, senderA, () -> transportA
            );
            LmpClientSession b = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS, envB, clock, senderB, () -> transportB
            );
            clients[0] = a;
            clients[1] = b;
            allowServerSink[0] = true;
            assertTrue(a.start(0, now));
            assertTrue(b.start(0, now));
            a.setServerRtt(20_000L, now);
            b.setServerRtt(20_000L, now);
            server.onAddEntity(101, 102, now);
            server.onAddEntity(102, 101, now);
            boolean granted = false;
            for (int i = 0; i < 120; i++)
            {
                long step = now + i * 10_000L;
                server.tick(step);
                a.tick(step);
                b.tick(step);
                if (!a.core().grants().isEmpty() && !b.core().grants().isEmpty())
                {
                    granted = true;
                    break;
                }
            }
            assertTrue(granted, "adaptive mode should grant a peer route when the server path is slow");
            assertTrue(a.core().links().stream().anyMatch(row -> row.ready()));
            assertTrue(b.core().links().stream().anyMatch(row -> row.ready()));
            assertEquals(
                    NativeLmp.MODE_PEERS,
                    a.core().state()[NativeLmp.CS_MODE] & (NativeLmp.MODE_PEERS
                                                           | NativeLmp.MODE_MESH | NativeLmp.MODE_RANDOM)
            );
            a.close();
            b.close();
            server.close();
        }
        finally
        {
            closeSafely(clients, server);
        }
    }

    @Test
    void adaptiveSavingFormulaUsesServerPathAndDirectRtt()
    {
        assertEquals(
                1_000_000L + 50_000L + 20_000L + 20_000L - 5_000L,
                LmpServerSession.adaptiveSavingMicros(
                        40_000L, 40_000L, 50_000L, 1_000_000L,
                        10_000L
                )
        );
        assertTrue(LmpServerSession.adaptiveSavingMicros(0L, 0L, 50_000L, 1_000_000L, 0L)
                   >= LmpConfig.defaults().enterSaving());
    }

    @Test
    void serverSessionAppliesTimingInMicroseconds()
    {
        LmpServerSession server = new LmpServerSession(
                LmpConfig.defaults(), 91L,
                (conn, channel, record) -> false
        );
        try
        {
            server.applyTiming(40, false);
            assertEquals(
                    LmpServerSession.SERVER_WAIT_MICROS,
                    server.core().state()[NativeLmp.SS_SERVER_WAIT]
            );
            assertEquals(40_000L, server.core().state()[NativeLmp.SS_PROCESSING_DELAY]);
            assertEquals(40_000L, server.appliedProcessingDelayMicros());
            server.applyTiming(0, true);
            assertEquals(0L, server.core().state()[NativeLmp.SS_PROCESSING_DELAY]);
            assertEquals(
                    LmpServerSession.SERVER_WAIT_MICROS,
                    server.core().state()[NativeLmp.SS_SERVER_WAIT]
            );
        }
        finally
        {
            server.close();
        }
    }

    private static void closeSafely(LmpClientSession[] clients, LmpServerSession server)
    {
        for (LmpClientSession client : clients)
        {
            if (client == null) continue;
            try
            {
                client.close();
            }
            catch (Throwable ignored)
            {
            }
        }
        if (server != null)
        {
            try
            {
                server.close();
            }
            catch (Throwable ignored)
            {
            }
        }
    }

    private static final class MutableClock implements PreviewClock
    {
        long now = 1_000L;

        @Override
        public long nowMillis()
        {
            return now;
        }

        void advance(long millis)
        {
            now += millis;
        }
    }

    private static final class RecordingUpstream implements LmpClientSession.UpstreamSender
    {
        final List<Record> upstreamRecords = new ArrayList<>();
        final List<SeqRecord> seqRecords = new ArrayList<>();

        @Override
        public boolean sendUpstream(int channel, byte[] record)
        {
            upstreamRecords.add(new Record(channel, record.clone()));
            return true;
        }

        @Override
        public boolean sendSeq(int stream, long sequence, byte[] element)
        {
            seqRecords.add(new SeqRecord(stream, sequence, element.clone()));
            return true;
        }
    }

    private record Record(int channel, byte[] record) { }

    private record SeqRecord(int stream, long sequence, byte[] element) { }

    private static final class FakeNetwork
    {
        private final Map<Integer, FakeTransport> byPort = new HashMap<>();
        private final Map<Integer, LinkRoute> routes = new HashMap<>();
        private int nextLinkId = 100;

        void register(int port, FakeTransport transport)
        {
            if (port > 0) byPort.put(port, transport);
        }

        void unregister(int port, FakeTransport transport)
        {
            if (port > 0) byPort.remove(port, transport);
        }

        int dial(FakeTransport from, long pair, int ipv4, int targetPort)
        {
            FakeTransport target = byPort.get(targetPort);
            if (target == null) return 0;
            int linkFrom = nextLinkId++;
            int linkTo = nextLinkId++;
            routes.put(linkFrom, new LinkRoute(from, target, linkTo));
            routes.put(linkTo, new LinkRoute(target, from, linkFrom));
            from.enqueue(new PeerEvent.Connected(linkFrom, pair, ipv4, targetPort));
            // Accepted side does not know the pair until PEER_HELLO; ephemeral-looking endpoint.
            target.enqueue(new PeerEvent.Connected(linkTo, 0L, ipv4, 55555));
            return linkFrom;
        }

        boolean send(FakeTransport from, int link, int channel, byte[] record)
        {
            LinkRoute route = routes.get(link);
            if (route == null) return false;
            route.target.enqueue(new PeerEvent.Received(
                    route.linkId, channel,
                    new OwnedBytes(record)
            ));
            return true;
        }

        void transportClosed(FakeTransport closed)
        {
            List<Integer> keys = new ArrayList<>(routes.keySet());
            for (Integer key : keys)
            {
                LinkRoute route = routes.get(key);
                if (route == null) continue;
                if (route.owner == closed)
                {
                    routes.remove(key);
                    route.target.enqueue(new PeerEvent.Closed(route.linkId, 0L, true));
                }
                else if (route.target == closed)
                {
                    routes.remove(key);
                    route.owner.enqueue(new PeerEvent.Closed(key, 0L, true));
                }
            }
        }

        boolean hangup(FakeTransport from, int link)
        {
            LinkRoute route = routes.remove(link);
            if (route == null) return false;
            LinkRoute reverse = routes.remove(route.linkId);
            route.target.enqueue(new PeerEvent.Closed(route.linkId, 0L, true));
            if (reverse != null) reverse.target.enqueue(new PeerEvent.Closed(reverse.linkId, 0L, true));
            return true;
        }
    }

    private record LinkRoute(FakeTransport owner, FakeTransport target, int linkId) { }

    private static final class FakeTransport implements PeerTransport
    {
        private final FakeNetwork network;
        private final int port;
        private final ArrayDeque<PeerEvent> events = new ArrayDeque<>();
        private boolean closed;

        FakeTransport(FakeNetwork network, int port)
        {
            this.network = network;
            this.port = port;
            network.register(port, this);
        }

        void enqueue(PeerEvent event)
        {
            events.add(event);
        }

        boolean isClosed()
        {
            return closed;
        }

        @Override
        public int listen(int requestedPort)
        {
            if (closed) return 0;
            return port;
        }

        @Override
        public int port()
        {
            return closed ? 0 : port;
        }

        @Override
        public int dial(long pair, int ipv4, int targetPort)
        {
            if (closed) return 0;
            return network.dial(this, pair, ipv4, targetPort);
        }

        @Override
        public boolean send(int link, int channel, byte[] record)
        {
            if (closed) return false;
            return network.send(this, link, channel, record);
        }

        @Override
        public boolean hangup(int link)
        {
            if (closed) return false;
            return network.hangup(this, link);
        }

        @Override
        public int drainEvents(int max, Consumer<PeerEvent> sink)
        {
            int count = 0;
            PeerEvent event;
            while (count < max && (event = events.poll()) != null)
            {
                sink.accept(event);
                count++;
            }
            return count;
        }

        @Override
        public void close()
        {
            if (closed) return;
            closed = true;
            network.unregister(port, this);
            network.transportClosed(this);
            events.clear();
        }
    }

    private static final class TestEnvironment implements PreviewEnvironment
    {
        final Map<Integer, Integer> publisherEntities = new HashMap<>();
        final Map<Integer, MovementState> confirmedMovement = new HashMap<>();
        final Map<Integer, StatusState> confirmedStatus = new HashMap<>();
        final Map<Integer, MovementState> displayMovement = new HashMap<>();
        final Map<Integer, Integer> displayLivingFlags = new HashMap<>();
        final Map<Integer, byte[]> displayMainHand = new HashMap<>();
        final Map<Integer, byte[]> displayOffHand = new HashMap<>();
        final Map<Long, Integer> confirmedBlocks = new HashMap<>();
        final Map<Long, Integer> displayBlocks = new HashMap<>();
        final List<MovementState> appliedMovement = new ArrayList<>();
        final List<MovementState> restoredMovement = new ArrayList<>();
        final List<HandCall> appliedHands = new ArrayList<>();
        final List<HandCall> restoredHands = new ArrayList<>();

        void addRemotePlayer(int publisherId, int entityId, MovementState movement,
                             StatusState status)
        {
            publisherEntities.put(publisherId, entityId);
            confirmedMovement.put(entityId, movement);
            displayMovement.put(entityId, movement);
            confirmedStatus.put(entityId, status);
            displayLivingFlags.put(entityId, status.livingFlags());
            displayMainHand.put(entityId, status.mainHand().bytes());
            displayOffHand.put(entityId, status.offHand().bytes());
        }

        void setConfirmedBlock(long pos, int state)
        {
            confirmedBlocks.put(pos, state);
            displayBlocks.put(pos, state);
        }

        @Override
        public int localPlayerEntityId() { return 999; }

        @Override
        public boolean isPublisherInCurrentLevel(int publisherId)
        {
            return publisherEntities.containsKey(publisherId);
        }

        @Override
        public int resolveRemotePlayerEntity(int publisherId)
        {
            return publisherEntities.getOrDefault(publisherId, -1);
        }

        @Override
        public boolean isBlockLoaded(long blockPos) { return true; }

        @Override
        public boolean isValidBlockStateId(int stateId) { return stateId >= 0; }

        @Override
        public boolean isBlockEntityState(int stateId) { return false; }

        @Override
        public boolean isValidEncodedStack(byte[] encodedStack) { return true; }

        @Override
        public MovementState confirmedMovement(int entityId)
        {
            return confirmedMovement.get(entityId);
        }

        @Override
        public StatusState confirmedStatus(int entityId)
        {
            return confirmedStatus.get(entityId);
        }

        @Override
        public int confirmedBlockState(long blockPos)
        {
            return confirmedBlocks.getOrDefault(blockPos, -1);
        }

        @Override
        public void applySneaking(int entityId, boolean sneaking) { }

        @Override
        public void swing(int entityId, CaptureObservation.Action action) { }

        @Override
        public void applyMovementDirect(int entityId, MovementState state)
        {
            appliedMovement.add(state);
            displayMovement.put(entityId, state);
        }

        @Override
        public void applyMovementPoseDirect(int entityId, MovementState state)
        {
            MovementState current = displayMovement.get(entityId);
            if (current == null) displayMovement.put(entityId, state);
            else displayMovement.put(
                    entityId, new MovementState(
                            current.x(), current.y(),
                            current.z(), current.yRot(), current.xRot(), state.headYaw(), state.flags()
                    )
            );
        }

        @Override
        public void restoreMovementDirect(int entityId, MovementState state)
        {
            restoredMovement.add(state);
            displayMovement.put(entityId, state);
        }

        @Override
        public void applyMovementAuthoritativeDirect(int entityId, MovementState state)
        {
            displayMovement.put(entityId, state);
        }

        @Override
        public void applyLivingFlagsDirect(int entityId, int livingFlags)
        {
            displayLivingFlags.put(entityId, livingFlags);
        }

        @Override
        public void restoreLivingFlagsDirect(int entityId, int livingFlags)
        {
            displayLivingFlags.put(entityId, livingFlags);
        }

        @Override
        public void applyHandDirect(int entityId, Hand hand, byte[] encodedStack)
        {
            appliedHands.add(new HandCall(hand, encodedStack.clone()));
            if (hand == Hand.MAIN_HAND) displayMainHand.put(entityId, encodedStack.clone());
            else displayOffHand.put(entityId, encodedStack.clone());
        }

        @Override
        public void restoreHandDirect(int entityId, Hand hand, byte[] encodedStack)
        {
            restoredHands.add(new HandCall(hand, encodedStack.clone()));
            if (hand == Hand.MAIN_HAND) displayMainHand.put(entityId, encodedStack.clone());
            else displayOffHand.put(entityId, encodedStack.clone());
        }

        @Override
        public void applyBlockDirect(long blockPos, int stateId)
        {
            displayBlocks.put(blockPos, stateId);
        }

        @Override
        public void restoreBlockDirect(long blockPos, int stateId)
        {
            displayBlocks.put(blockPos, stateId);
        }

    }

    private record HandCall(Hand hand, byte[] bytes) { }
}
