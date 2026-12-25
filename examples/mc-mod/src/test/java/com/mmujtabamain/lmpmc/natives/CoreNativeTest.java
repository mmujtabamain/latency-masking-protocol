package com.mmujtabamain.lmpmc.natives;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.util.Arrays;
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
        for (int round = 0; round < 512; round++)
        {
            if (!pumpOnce(server, a, b, now)) return;
        }
        throw new AssertionError("pump did not settle");
    }

    private static CoreClient.Event nextEvent(CoreClient client, int type, long stream)
    {
        for (int i = 0; i < 128; i++)
        {
            CoreClient.Event event = client.pollEvent();
            if (event == null) break;
            if (event.type() == type && (stream == 0 || event.stream() == stream)) return event;
        }
        throw new AssertionError("missing event type " + type + " stream " + stream);
    }

    private static void expectPreview(CoreClient client, long stream, long sequence, int element,
                                      byte[] payload)
    {
        CoreClient.Event event = nextEvent(client, NativeLmp.EVENT_PREVIEW, stream);
        assertEquals(stream, event.stream());
        assertEquals(sequence, event.sequence());
        assertEquals(element, event.element());
        assertArrayEquals(payload, event.payload());
    }

    private static void expectVerdict(CoreClient client, long stream, long sequence,
                                      boolean accepted, byte[] digest)
    {
        CoreClient.Event event = nextEvent(client, NativeLmp.EVENT_VERDICT, stream);
        assertEquals(stream, event.stream());
        assertEquals(sequence, event.sequence());
        assertEquals(accepted, event.accepted());
        assertEquals(accepted ? 1 : 0, event.flags() & 1);
        if (accepted)
        {
            assertEquals(NativeLmp.DIGEST_SIZE, event.payload().length);
            assertArrayEquals(digest, event.payload());
        }
        else
        {
            assertEquals(0, event.payload().length);
        }
    }

    private static CoreServer.Submission pollSubmission(CoreServer server, int conn, long session,
                                                        int player, long stream, long sequence,
                                                        byte[] element)
    {
        CoreServer.Submission submission = server.pollSubmission();
        assertNotNull(submission, "missing submission stream " + stream + " sequence " + sequence);
        assertEquals(conn, submission.conn());
        assertEquals(session, submission.session());
        assertEquals(player, submission.player());
        assertEquals(stream, submission.stream());
        assertEquals(sequence, submission.sequence());
        assertArrayEquals(element, submission.element());
        return submission;
    }

    private static byte[] sha256(byte[] bytes)
    {
        try
        {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        }
        catch (Exception impossible)
        {
            throw new AssertionError(impossible);
        }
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
        assertNull(server.pollSubmission());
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
    void streamsOneThreeFourPreviewVerdictCoverageRelayAndCleanup()
    {
        CoreServer server = new CoreServer(LmpConfig.defaults(), 7L);
        CoreClient a = new CoreClient(
                LmpConfig.defaults(), NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH,
                40000
        );
        CoreClient b = new CoreClient(
                LmpConfig.defaults(), NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH | NativeLmp.MODE_RELAY,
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
            boolean seen1 = false, seen3 = false, seen4 = false;
            for (CoreClient.StreamRow row : streams)
            {
                assertEquals(0L, row.publishers());
                assertEquals(0L, row.groups());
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
            }
            assertTrue(seen1 && seen3 && seen4);

            CoreServer.SessionRow serverA = server.session(1);
            CoreServer.SessionRow serverB = server.session(2);
            assertNotNull(serverA);
            assertNotNull(serverB);
            assertTrue(serverA.hello() && serverB.hello());
            assertTrue(serverA.peers() && serverB.peers());
            assertEquals(sessionA, serverA.session());
            assertEquals(101, serverA.player());
            assertEquals(2, server.sessions().size());

            // Stream 2 is not offered and is rejected on publish, coverage and relay.
            NativeLmpException publish2 = assertThrows(
                    NativeLmpException.class,
                    () -> a.publish(2, new byte[4], now)
            );
            assertEquals(NativeLmp.UNSUPPORTED, publish2.status());
            NativeLmpException coverage2 = assertThrows(
                    NativeLmpException.class,
                    () -> server.coverage(1, 2, 1)
            );
            assertEquals(NativeLmp.NOT_FOUND, coverage2.status());
            NativeLmpException relay2 = assertThrows(
                    NativeLmpException.class,
                    () -> server.relay(1, 2, 1, new byte[4])
            );
            assertEquals(NativeLmp.NOT_FOUND, relay2.status());
            NativeLmpException badSize = assertThrows(
                    NativeLmpException.class,
                    () -> a.publish(NativeLmp.BLOCK_STREAM, new byte[5], now)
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
            assertTrue(a.links().stream().anyMatch(CoreClient.ClientLinkRow::ready));
            assertTrue(b.links().stream().anyMatch(CoreClient.ClientLinkRow::ready));
            assertEquals(1L, a.state()[NativeLmp.CS_GRANT_COUNT]);
            assertTrue(a.state()[NativeLmp.CS_LINK_COUNT] >= 1);

            // Stream 3: publish -> submission -> preview -> digest verdict -> coverage.
            byte[] block = new byte[NativeLmp.BLOCK_ELEMENT];
            for (int i = 0; i < block.length; i++) block[i] = (byte) (i + 1);
            assertEquals(1L, a.publish(NativeLmp.BLOCK_STREAM, block, now));
            pump(server, a, b, now);
            pollSubmission(server, 1, sessionA, 101, NativeLmp.BLOCK_STREAM, 1, block);
            expectPreview(b, NativeLmp.BLOCK_STREAM, 1, NativeLmp.BLOCK_ELEMENT, block);
            assertEquals(1, b.publisherCount(NativeLmp.BLOCK_STREAM));
            CoreClient.PublisherRow info = b.publisherInfoBySession(
                    NativeLmp.BLOCK_STREAM,
                    sessionA
            );
            assertNotNull(info);
            assertEquals(0L, info.coverage());
            assertEquals(1L, info.newest());
            assertNotNull(b.publisherInfo(NativeLmp.BLOCK_STREAM, 0));
            byte[] blockDigest = sha256(block);
            server.verdict(1, NativeLmp.BLOCK_STREAM, 1, true, blockDigest);
            server.coverage(1, NativeLmp.BLOCK_STREAM, 1);
            pump(server, a, b, now);
            expectVerdict(b, NativeLmp.BLOCK_STREAM, 1, true, blockDigest);
            CoreClient.Event coverageEvent = nextEvent(b, NativeLmp.EVENT_COVERAGE, NativeLmp.BLOCK_STREAM);
            assertEquals(1L, coverageEvent.sequence());
            assertEquals(NativeLmp.BLOCK_ELEMENT, coverageEvent.element());
            expectVerdict(a, NativeLmp.BLOCK_STREAM, 1, true, blockDigest);
            assertTrue(b.state()[NativeLmp.CS_COVERAGE_RECEIVED] >= 1);
            assertTrue(b.state()[NativeLmp.CS_VERDICTS_ACCEPTED] >= 1);
            assertEquals(1L, b.publisherInfoBySession(NativeLmp.BLOCK_STREAM, sessionA).coverage());

            // Mismatching and empty digests offered as accepted are relayed as rejections.
            assertEquals(2L, a.publish(NativeLmp.BLOCK_STREAM, block, now));
            pump(server, a, b, now);
            pollSubmission(server, 1, sessionA, 101, NativeLmp.BLOCK_STREAM, 2, block);
            expectPreview(b, NativeLmp.BLOCK_STREAM, 2, NativeLmp.BLOCK_ELEMENT, block);
            byte[] wrong = blockDigest.clone();
            wrong[0] ^= 0x55;
            server.verdict(1, NativeLmp.BLOCK_STREAM, 2, true, wrong);
            pump(server, a, b, now);
            expectVerdict(b, NativeLmp.BLOCK_STREAM, 2, false, null);
            expectVerdict(a, NativeLmp.BLOCK_STREAM, 2, false, null);

            assertEquals(3L, a.publish(NativeLmp.BLOCK_STREAM, block, now));
            pump(server, a, b, now);
            pollSubmission(server, 1, sessionA, 101, NativeLmp.BLOCK_STREAM, 3, block);
            expectPreview(b, NativeLmp.BLOCK_STREAM, 3, NativeLmp.BLOCK_ELEMENT, block);
            server.verdict(1, NativeLmp.BLOCK_STREAM, 3, true, null);
            pump(server, a, b, now);
            expectVerdict(b, NativeLmp.BLOCK_STREAM, 3, false, null);
            expectVerdict(a, NativeLmp.BLOCK_STREAM, 3, false, null);

            // Explicit rejection and a second accepted verdict.
            assertEquals(4L, a.publish(NativeLmp.BLOCK_STREAM, block, now));
            pump(server, a, b, now);
            pollSubmission(server, 1, sessionA, 101, NativeLmp.BLOCK_STREAM, 4, block);
            expectPreview(b, NativeLmp.BLOCK_STREAM, 4, NativeLmp.BLOCK_ELEMENT, block);
            server.verdict(1, NativeLmp.BLOCK_STREAM, 4, false, blockDigest);
            pump(server, a, b, now);
            expectVerdict(b, NativeLmp.BLOCK_STREAM, 4, false, null);
            expectVerdict(a, NativeLmp.BLOCK_STREAM, 4, false, null);

            assertEquals(5L, a.publish(NativeLmp.BLOCK_STREAM, block, now));
            pump(server, a, b, now);
            pollSubmission(server, 1, sessionA, 101, NativeLmp.BLOCK_STREAM, 5, block);
            expectPreview(b, NativeLmp.BLOCK_STREAM, 5, NativeLmp.BLOCK_ELEMENT, block);
            server.verdict(1, NativeLmp.BLOCK_STREAM, 5, true, blockDigest);
            server.coverage(1, NativeLmp.BLOCK_STREAM, 5);
            pump(server, a, b, now);
            expectVerdict(b, NativeLmp.BLOCK_STREAM, 5, true, blockDigest);
            assertEquals(
                    5L,
                    nextEvent(b, NativeLmp.EVENT_COVERAGE, NativeLmp.BLOCK_STREAM).sequence()
            );
            expectVerdict(a, NativeLmp.BLOCK_STREAM, 5, true, blockDigest);

            // A preview at or below coverage is dropped by client validation.
            assertEquals(1, a.preview(NativeLmp.BLOCK_STREAM, sessionA, 1, block, now));
            pump(server, a, b, now);
            assertTrue(b.state()[NativeLmp.CS_PREVIEWS_LATE] >= 1);

            // Stream-aware relay validates elements and reaches relay-mode subscribers.
            server.relay(1, NativeLmp.BLOCK_STREAM, 6, block);
            NativeLmpException badRelay = assertThrows(
                    NativeLmpException.class,
                    () -> server.relay(1, NativeLmp.BLOCK_STREAM, 7, new byte[5])
            );
            assertEquals(NativeLmp.INVALID_ARGUMENT, badRelay.status());
            pump(server, a, b, now);
            expectPreview(b, NativeLmp.BLOCK_STREAM, 6, NativeLmp.BLOCK_ELEMENT, block);
            CoreClient.PublisherRow relayed = b.publisherInfoBySession(
                    NativeLmp.BLOCK_STREAM,
                    sessionA
            );
            assertNotNull(relayed);
            assertEquals(6L, relayed.newest());
            assertTrue(relayed.lastRelayed() > 0);

            // Stream 1 movement and stream 4 status work on the same route.
            byte[] movement = new byte[NativeLmp.MOVEMENT_ELEMENT];
            for (int i = 0; i < movement.length; i++) movement[i] = (byte) (i + 11);
            assertEquals(1L, a.publish(NativeLmp.MOVEMENT_STREAM, movement, now));
            pump(server, a, b, now);
            pollSubmission(server, 1, sessionA, 101, NativeLmp.MOVEMENT_STREAM, 1, movement);
            expectPreview(b, NativeLmp.MOVEMENT_STREAM, 1, NativeLmp.MOVEMENT_ELEMENT, movement);
            byte[] moveDigest = sha256(movement);
            server.verdict(1, NativeLmp.MOVEMENT_STREAM, 1, true, moveDigest);
            server.coverage(1, NativeLmp.MOVEMENT_STREAM, 1);
            pump(server, a, b, now);
            expectVerdict(b, NativeLmp.MOVEMENT_STREAM, 1, true, moveDigest);
            assertEquals(
                    1L,
                    nextEvent(b, NativeLmp.EVENT_COVERAGE, NativeLmp.MOVEMENT_STREAM).sequence()
            );
            expectVerdict(a, NativeLmp.MOVEMENT_STREAM, 1, true, moveDigest);

            // Explicit client preview on a stream with no matching submission.
            assertEquals(1, a.preview(NativeLmp.MOVEMENT_STREAM, sessionA, 2, movement, now));
            pump(server, a, b, now);
            expectPreview(b, NativeLmp.MOVEMENT_STREAM, 2, NativeLmp.MOVEMENT_ELEMENT, movement);

            byte[] status = new byte[NativeLmp.STATUS_ELEMENT];
            for (int i = 0; i < status.length; i++) status[i] = (byte) (i + 21);
            assertEquals(1L, a.publish(NativeLmp.STATUS_STREAM, status, now));
            pump(server, a, b, now);
            pollSubmission(server, 1, sessionA, 101, NativeLmp.STATUS_STREAM, 1, status);
            expectPreview(b, NativeLmp.STATUS_STREAM, 1, NativeLmp.STATUS_ELEMENT, status);
            byte[] statusDigest = sha256(status);
            server.verdict(1, NativeLmp.STATUS_STREAM, 1, true, statusDigest);
            server.coverage(1, NativeLmp.STATUS_STREAM, 1);
            pump(server, a, b, now);
            expectVerdict(b, NativeLmp.STATUS_STREAM, 1, true, statusDigest);
            assertEquals(
                    1L,
                    nextEvent(b, NativeLmp.EVENT_COVERAGE, NativeLmp.STATUS_STREAM).sequence()
            );
            expectVerdict(a, NativeLmp.STATUS_STREAM, 1, true, statusDigest);

            // Membership and server metrics expose the new element model.
            var members = server.members();
            assertTrue(members.size() >= 2);
            boolean publish = false, subscribe = false;
            for (CoreServer.MemberRow member : members)
            {
                if (member.session() == sessionA && member.group() == sessionA
                    && member.role() == NativeLmp.ROLE_PUBLISH) publish = true;
                if (member.session() == sessionB && member.group() == sessionA
                    && member.role() == NativeLmp.ROLE_SUBSCRIBE) subscribe = true;
            }
            assertTrue(publish && subscribe);
            assertFalse(server.groups().isEmpty());
            assertNotNull(server.measurements());
            assertFalse(server.grants().isEmpty());

            long[] metrics = server.metrics();
            assertEquals(7L, metrics[NativeLmp.SM_SUBMISSIONS]);
            assertEquals(7L, metrics[NativeLmp.SM_VERDICTS]);
            assertEquals(4L, metrics[NativeLmp.SM_ACCEPTED]);
            assertEquals(3L, metrics[NativeLmp.SM_REJECTED]);
            assertEquals(2L, metrics[NativeLmp.SM_MISMATCHES]);
            assertEquals(1L, metrics[NativeLmp.SM_INVALID]);
            assertTrue(metrics[NativeLmp.SM_RELAYED] >= 8);
            assertTrue(metrics[NativeLmp.SM_COVERAGE] >= 3);

            assertThrows(
                    NativeLmpException.class,
                    () -> server.receive(1, 3, new byte[0], now)
            );
            assertTrue(NativeLmp.serverReceive(0, 1, 3, new byte[0], 0, now) < 0);
            a.service(now + 10_000);
            b.service(now + 10_000);
            server.service(now + 10_000);
            server.disconnect(1, now + 20_000);
            server.disconnect(2, now + 20_000);
            pump(server, a, b, now + 20_000);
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
}
