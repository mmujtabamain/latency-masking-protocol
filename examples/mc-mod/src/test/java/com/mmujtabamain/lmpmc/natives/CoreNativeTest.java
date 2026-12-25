package com.mmujtabamain.lmpmc.natives;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class CoreNativeTest
{
    private static final int LINK_A = 7;
    private static final int LINK_B = 8;
    private static final int PEER_IPV4 = 0x7f000001;

    @BeforeAll
    static void requireNative()
    {
        Assumptions.assumeTrue(
                NativeLoader.isAvailable(),
                () -> "native library not staged: " + NativeLoader.failureReason()
        );
    }

    private static long[] defaultConfig()
    {
        return LmpConfig.defaults().toNative();
    }

    private static boolean pumpOnce(CoreServer server, CoreClient a, CoreClient b, long now)
    {
        boolean progressed = false;
        CoreServer.Outbound out;
        while ((out = server.pollOutbound()) != null)
        {
            progressed = true;
            CoreClient target = out.conn() == 1 ? a : out.conn() == 2 ? b : null;
            if (target != null) target.receive(0, out.channel(), out.record(), now);
        }
        CoreClient.Outbound clientOut;
        while ((clientOut = a.pollOutbound()) != null)
        {
            progressed = true;
            if (clientOut.conn() == NativeLmp.UPSTREAM)
                server.receive(1, clientOut.channel(), clientOut.record(), now);
            else if (clientOut.conn() == LINK_A)
                b.receive(LINK_B, clientOut.channel(), clientOut.record(), now);
            else
                throw new AssertionError("unexpected a outbound conn " + clientOut.conn());
        }
        while ((clientOut = b.pollOutbound()) != null)
        {
            progressed = true;
            if (clientOut.conn() == NativeLmp.UPSTREAM)
                server.receive(2, clientOut.channel(), clientOut.record(), now);
            else if (clientOut.conn() == LINK_B)
                a.receive(LINK_A, clientOut.channel(), clientOut.record(), now);
            else
                throw new AssertionError("unexpected b outbound conn " + clientOut.conn());
        }
        return progressed;
    }

    private static void pump(CoreServer server, CoreClient a, CoreClient b, long now)
    {
        for (int round = 0; round < 256; round++)
        {
            if (!pumpOnce(server, a, b, now)) return;
        }
        throw new AssertionError("pump did not settle");
    }

    @Test
    void abiVersionCreateDestroyAndFailureHandling()
    {
        assertEquals(NativeLmp.ABI_VERSION, NativeLmp.abiVersion());

        // Raw JNI rejects null handles and invalid arguments without crashing the JVM.
        assertEquals(NativeLmp.INVALID_HANDLE, NativeLmp.clientStart(0));
        assertEquals(NativeLmp.INVALID_HANDLE, NativeLmp.serverDisconnect(0, 1, -1));
        assertTrue(NativeLmp.serverReceive(0, 1, 3, new byte[0], 0, 0) < 0);

        CoreClient client = new CoreClient(
                LmpConfig.defaults(), NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH,
                0
        );
        client.start();
        client.service(1_000L);
        client.close();
        assertTrue(client.isClosed());
        client.close(); // idempotent
        assertThrows(IllegalStateException.class, () -> client.service(2_000L));

        CoreServer server = new CoreServer(LmpConfig.defaults(), 11L);
        assertEquals(0L, server.state()[NativeLmp.SS_SESSION_COUNT]);
        server.service(1_000L);
        server.close();
        assertTrue(server.isClosed());
        server.close();
        assertThrows(IllegalStateException.class, () -> server.service(2_000L));

        // Owner-thread checks fail closed.
        CoreClient owner = new CoreClient(
                LmpConfig.defaults(), NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH,
                0
        );
        try
        {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread other = new Thread(
                    () ->
                    {
                        try
                        {
                            owner.service(1_000L);
                        }
                        catch (Throwable error)
                        {
                            failure.set(error);
                        }
                    }, "lmp-native-off-owner"
            );
            other.start();
            try
            {
                other.join(5_000L);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            assertInstanceOf(IllegalStateException.class, failure.get());
        }
        finally
        {
            owner.close();
        }
    }

    @Test
    void repeatedStartStopAndJoinLeaveLeaveNoStateBehind()
    {
        for (int i = 0; i < 20; i++)
        {
            CoreServer server = new CoreServer(LmpConfig.defaults(), 100L + i);
            CoreClient client = new CoreClient(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, 41000 + i
            );
            try
            {
                client.start();
                long session = server.connect(1, 501 + i, PEER_IPV4, 51000 + i);
                assertTrue(session != 0);
                assertEquals(1L, server.state()[NativeLmp.SS_SESSION_COUNT]);
                pump(server, client, client, 1_000_000L + i);
                server.disconnect(1, 2_000_000L + i);
                assertEquals(0L, server.state()[NativeLmp.SS_SESSION_COUNT]);
                assertEquals(0L, server.state()[NativeLmp.SS_GRANT_COUNT]);
            }
            finally
            {
                client.close();
                server.close();
            }
        }
    }

    @Test
    void streamsOneThreeFourPreviewCoverageExpiryAndStreamTwoUnavailable()
    {
        CoreServer server = new CoreServer(LmpConfig.defaults(), 7L);
        CoreClient a = new CoreClient(
                LmpConfig.defaults(), NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH,
                40000
        );
        CoreClient b = new CoreClient(
                LmpConfig.defaults(), NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH,
                40001
        );
        try
        {
            long now = 1_000_000L;
            a.start();
            b.start();
            a.setRtt(40_000L, now);
            long sessionA = server.connect(1, 101, PEER_IPV4, 50001);
            long sessionB = server.connect(2, 102, PEER_IPV4, 50002);
            assertTrue(sessionA != 0 && sessionB != 0);
            pump(server, a, b, now);

            long[] stateA = a.state();
            long[] stateB = b.state();
            assertEquals(1L, stateA[NativeLmp.CS_WELCOMED]);
            assertEquals(1L, stateB[NativeLmp.CS_WELCOMED]);
            assertEquals(stateA[NativeLmp.CS_SESSION], sessionA);
            assertEquals(stateB[NativeLmp.CS_SESSION], sessionB);
            assertEquals(101, a.playerOf(sessionA));
            assertEquals(sessionA, a.sessionOf(101));

            var streams = a.streams();
            assertEquals(3, streams.size());
            boolean seen1 = false, seen2 = false, seen3 = false, seen4 = false;
            for (CoreClient.StreamRow row : streams)
            {
                assertEquals(3L, row.policy()); // COVERED
                if (row.stream() == NativeLmp.MOVEMENT_STREAM)
                {
                    seen1 = true;
                    assertEquals(NativeLmp.MOVEMENT_ELEMENT, row.element());
                    assertEquals(3 * NativeLmp.MOVEMENT_ELEMENT, row.payloadBound());
                }
                else if (row.stream() == NativeLmp.BLOCK_STREAM)
                {
                    seen3 = true;
                    assertEquals(NativeLmp.BLOCK_ELEMENT, row.element());
                    assertEquals(3 * NativeLmp.BLOCK_ELEMENT, row.payloadBound());
                }
                else if (row.stream() == NativeLmp.STATUS_STREAM)
                {
                    seen4 = true;
                    assertEquals(NativeLmp.STATUS_ELEMENT, row.element());
                    assertEquals(3 * NativeLmp.STATUS_ELEMENT, row.payloadBound());
                }
                else if (row.stream() == NativeLmp.OPERATION_STREAM)
                {
                    seen2 = true;
                }
            }
            assertTrue(seen1 && seen3 && seen4 && !seen2);

            CoreServer.SessionRow serverA = server.session(1);
            CoreServer.SessionRow serverB = server.session(2);
            assertNotNull(serverA);
            assertNotNull(serverB);
            assertTrue(serverA.hello() && serverB.hello());
            assertFalse(serverA.operationsOffered());
            assertFalse(serverB.operationsOffered());
            assertEquals(sessionA, serverA.session());

            // Stream 2 is not offered and is rejected on publish and coverage.
            byte[] small = new byte[4];
            NativeLmpException publish2 = assertThrows(
                    NativeLmpException.class,
                    () -> a.publishCovered(NativeLmp.OPERATION_STREAM, 1, small, now)
            );
            assertEquals(NativeLmp.UNSUPPORTED, publish2.status());
            NativeLmpException coverage2 = assertThrows(
                    NativeLmpException.class,
                    () -> server.coverageStream(1, NativeLmp.OPERATION_STREAM, 1)
            );
            assertEquals(NativeLmp.NOT_FOUND, coverage2.status());
            NativeLmpException badSize = assertThrows(
                    NativeLmpException.class,
                    () -> a.publishCovered(NativeLmp.BLOCK_STREAM, 1, new byte[5], now)
            );
            assertEquals(NativeLmp.INVALID_ARGUMENT, badSize.status());

            // Interest, introduction, dial polling, grant and peer open.
            server.interest(1, 2, true, now);
            pump(server, a, b, now);
            long pair = server.introduce(1, 2, 0L, now);
            assertTrue(pair != 0);
            pump(server, a, b, now);
            // Lower session (a) polls exactly one dial request for the introduced pair.
            CoreClient.Dial dial = a.pollDial();
            assertNotNull(dial);
            assertEquals(pair, dial.pair());
            assertEquals(PEER_IPV4, dial.ipv4());
            assertEquals(40001L, dial.port());
            assertEquals(sessionB, dial.partner());
            assertNull(b.pollDial());

            long grant = server.grant(1, 2, 0L, now);
            assertTrue(grant != 0);
            pump(server, a, b, now);
            a.peerOpened(LINK_A, pair, PEER_IPV4, 40001, now);
            b.peerOpened(LINK_B, pair, PEER_IPV4, 40000, now);
            pump(server, a, b, now);
            assertEquals(1, a.grants().size());
            assertEquals(1, b.grants().size());

            // Stream 3: publish -> preview event -> coverage checkpoint.
            byte[] blockPayload = new byte[NativeLmp.BLOCK_ELEMENT];
            for (int i = 0; i < blockPayload.length; i++) blockPayload[i] = (byte) (i + 1);
            assertEquals(1, a.publishCovered(NativeLmp.BLOCK_STREAM, 1, blockPayload, now));
            pump(server, a, b, now);
            CoreClient.Event preview = pollEvent(
                    b, NativeLmp.EVENT_PREVIEW,
                    NativeLmp.BLOCK_STREAM
            );
            assertEquals(1, preview.sequence());
            assertEquals(NativeLmp.BLOCK_ELEMENT, preview.element());
            assertArrayEquals(blockPayload, preview.payload());
            assertEquals(1, b.publisherCount(NativeLmp.BLOCK_STREAM));
            CoreClient.PublisherRow info = b.publisherInfoBySession(
                    NativeLmp.BLOCK_STREAM,
                    sessionA
            );
            assertNotNull(info);
            assertEquals(0L, info.coverage());
            assertEquals(1L, info.newest());
            CoreClient.PublisherLatest latest = b.publisherLatest(
                    NativeLmp.BLOCK_STREAM, sessionA,
                    now
            );
            assertNotNull(latest);
            assertEquals(1L, latest.sequence());
            assertArrayEquals(blockPayload, latest.element());
            assertArrayEquals(
                    blockPayload,
                    b.publisherElement(NativeLmp.BLOCK_STREAM, sessionA, 1)
            );

            server.coverageStream(1, NativeLmp.BLOCK_STREAM, 1);
            pump(server, a, b, now);
            CoreClient.Event checkpoint = pollEvent(
                    b, NativeLmp.EVENT_CHECKPOINT,
                    NativeLmp.BLOCK_STREAM
            );
            assertEquals(1, checkpoint.sequence());
            assertNull(b.publisherLatest(NativeLmp.BLOCK_STREAM, sessionA, now));

            // Stream 1 works on the same route.
            byte[] movement = new byte[NativeLmp.MOVEMENT_ELEMENT];
            for (int i = 0; i < movement.length; i++) movement[i] = (byte) (i + 11);
            assertEquals(1, a.publishCovered(NativeLmp.MOVEMENT_STREAM, 1, movement, now));
            pump(server, a, b, now);
            CoreClient.Event movePreview = pollEvent(
                    b, NativeLmp.EVENT_PREVIEW,
                    NativeLmp.MOVEMENT_STREAM
            );
            assertEquals(1, movePreview.sequence());
            assertArrayEquals(movement, movePreview.payload());
            server.coverageStream(1, NativeLmp.MOVEMENT_STREAM, 1);
            pump(server, a, b, now);
            assertEquals(
                    1, pollEvent(
                            b, NativeLmp.EVENT_CHECKPOINT,
                            NativeLmp.MOVEMENT_STREAM
                    ).sequence()
            );

            // Stream 4 preview expires without coverage and reports stream/element size.
            byte[] status = new byte[NativeLmp.STATUS_ELEMENT];
            for (int i = 0; i < status.length; i++) status[i] = (byte) (i + 21);
            assertEquals(1, a.publishCovered(NativeLmp.STATUS_STREAM, 1, status, now));
            pump(server, a, b, now);
            CoreClient.Event statusPreview = pollEvent(
                    b, NativeLmp.EVENT_PREVIEW,
                    NativeLmp.STATUS_STREAM
            );
            assertEquals(NativeLmp.STATUS_ELEMENT, statusPreview.element());
            assertArrayEquals(status, statusPreview.payload());
            long later = now + 5_500_000L;
            a.service(now);
            b.service(later);
            CoreClient.Event expire = pollEvent(
                    b, NativeLmp.EVENT_EXPIRE,
                    NativeLmp.STATUS_STREAM
            );
            assertEquals(1, expire.sequence());
            assertEquals(NativeLmp.STATUS_ELEMENT, expire.element());
            assertNull(b.publisherLatest(NativeLmp.STATUS_STREAM, sessionA, later));

            // Local covered checkpoint is stream-aware and rejects stream 2.
            b.coveredCheckpoint(NativeLmp.BLOCK_STREAM, sessionA, 2, now);
            assertEquals(
                    2, pollEvent(
                            b, NativeLmp.EVENT_CHECKPOINT,
                            NativeLmp.BLOCK_STREAM
                    ).sequence()
            );
            assertThrows(
                    NativeLmpException.class,
                    () -> b.coveredCheckpoint(NativeLmp.OPERATION_STREAM, sessionA, 2, now)
            );
            assertEquals(
                    2L, b.publisherInfoBySession(NativeLmp.BLOCK_STREAM, sessionA)
                         .coverage()
            );

            server.disconnect(1, later);
            server.disconnect(2, later);
            assertEquals(0L, server.state()[NativeLmp.SS_SESSION_COUNT]);
            assertFalse(server.metrics()[NativeLmp.SM_INVALID] > 0);
        }
        finally
        {
            a.close();
            b.close();
            server.close();
        }
    }

    @Test
    void peerHangupQueueAndDisconnectCleanup()
    {
        CoreServer server = new CoreServer(LmpConfig.defaults(), 9L);
        CoreClient a = new CoreClient(
                LmpConfig.defaults(),
                NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, 42000
        );
        CoreClient b = new CoreClient(
                LmpConfig.defaults(),
                NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH, 42001
        );
        try
        {
            long now = 5_000_000L;
            a.start();
            b.start();
            server.connect(1, 201, PEER_IPV4, 52001);
            server.connect(2, 202, PEER_IPV4, 52002);
            pump(server, a, b, now);
            server.interest(1, 2, true, now);
            pump(server, a, b, now);
            long pair = server.introduce(1, 2, 0L, now);
            assertTrue(pair != 0);
            pump(server, a, b, now);
            long grant = server.grant(1, 2, 0L, now);
            assertTrue(grant != 0);
            pump(server, a, b, now);
            a.peerOpened(LINK_A, pair, PEER_IPV4, 42001, now);
            b.peerOpened(LINK_B, pair, PEER_IPV4, 42000, now);
            pump(server, a, b, now);
            assertTrue(a.links().stream().anyMatch(link -> link.conn() == LINK_A));

            // Disabling peers hangs up links through the owner-thread hangup queue.
            a.setMode(NativeLmp.MODE_MESH, 42000, now);
            assertEquals(LINK_A, a.pollHangup());
            assertTrue(a.links().isEmpty());

            server.disconnect(1, now);
            server.disconnect(2, now);
            pump(server, a, b, now);
            assertEquals(0L, server.state()[NativeLmp.SS_SESSION_COUNT]);
            assertEquals(0L, server.state()[NativeLmp.SS_GRANT_COUNT]);
        }
        finally
        {
            a.close();
            b.close();
            server.close();
        }
    }

    private static CoreClient.Event pollEvent(CoreClient client, int type, long stream)
    {
        for (int i = 0; i < 16; i++)
        {
            CoreClient.Event event = client.pollEvent();
            if (event == null) break;
            if (event.type() == type && event.stream() == stream) return event;
        }
        throw new AssertionError("missing event type " + type + " stream " + stream);
    }
}
