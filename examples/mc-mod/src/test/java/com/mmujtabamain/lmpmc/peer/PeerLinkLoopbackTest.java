package com.mmujtabamain.lmpmc.peer;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class PeerLinkLoopbackTest
{
    private static final long TIMEOUT_NANOS = 5_000_000_000L;

    @Test
    void loopbackListenDialHandshakeAndBothDirectionFrames()
    {
        PeerLinkManager acceptor = new PeerLinkManager();
        PeerLinkManager dialer = new PeerLinkManager();
        try
        {
            int port = acceptor.listen(0);
            assertTrue(port > 0);
            assertEquals(port, acceptor.port());
            assertEquals(port, acceptor.localPort());
            assertTrue(acceptor.isListening());

            long pair = 0x1122334455667788L;
            int dialerLink = dialer.dial(pair, 0x7f000001, port);
            assertTrue(dialerLink > 0);

            List<PeerEvent> dialerEvents = new ArrayList<>();
            PeerEvent.Connected dialerConnected = awaitEvent(
                    dialer, dialerEvents,
                    PeerEvent.Connected.class, event -> event.linkId() == dialerLink
            );
            assertEquals(pair, dialerConnected.pair());
            assertEquals(0x7f000001, dialerConnected.ipv4());
            assertEquals(port, dialerConnected.port());

            List<PeerEvent> acceptorEvents = new ArrayList<>();
            PeerEvent.Connected acceptorConnected = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Connected.class, event -> true
            );
            assertEquals(0L, acceptorConnected.pair());
            assertEquals(0x7f000001, acceptorConnected.ipv4());
            assertTrue(acceptorConnected.port() > 0);
            assertTrue(dialer.isOpen(dialerLink));
            assertTrue(acceptor.isOpen(acceptorConnected.linkId()));
            assertEquals(1, dialer.activeLinkCount());
            assertEquals(1, acceptor.activeLinkCount());

            byte[] record = {1, 0, 0, 0, 7, 8, 9};
            assertTrue(dialer.send(dialerLink, 3, record));
            record[0] = 99; // sent bytes must have been copied before the async write
            PeerEvent.Received received = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Received.class, event -> event.channel() == 3
            );
            assertEquals(acceptorConnected.linkId(), received.linkId());
            assertArrayEquals(new byte[]{1, 0, 0, 0, 7, 8, 9}, received.recordBytes());
            assertEquals(new PeerFrame(3, new byte[]{1, 0, 0, 0, 7, 8, 9}), received.frame());

            byte[] reply = new byte[PeerProtocol.PACKET_CEILING];
            for (int i = 0; i < reply.length; i++) reply[i] = (byte) (i * 13 + 1);
            assertTrue(acceptor.send(acceptorConnected.linkId(), 2, reply));
            PeerEvent.Received replyReceived = awaitEvent(
                    dialer, dialerEvents,
                    PeerEvent.Received.class, event -> event.channel() == 2
            );
            assertEquals(dialerLink, replyReceived.linkId());
            assertArrayEquals(reply, replyReceived.recordBytes());
        }
        finally
        {
            dialer.close();
            acceptor.close();
        }
    }

    @Test
    void peerLinksApplyLiveInboundAndOutboundDelayStage() throws Exception
    {
        java.util.concurrent.atomic.AtomicInteger inbound =
                new java.util.concurrent.atomic.AtomicInteger(70);
        java.util.concurrent.atomic.AtomicInteger outbound =
                new java.util.concurrent.atomic.AtomicInteger(70);
        PeerLinkManager acceptor = new PeerLinkManager(
                PeerLinkManager.defaultLoops(), 16,
                Thread.currentThread(), inbound::get, outbound::get
        );
        PeerLinkManager dialer = new PeerLinkManager();
        try
        {
            int port = acceptor.listen(0, "127.0.0.1");
            assertTrue(port > 0);
            int linkId = dialer.dial(21L, 0x7f000001, port);
            List<PeerEvent> dialerEvents = new ArrayList<>();
            List<PeerEvent> acceptorEvents = new ArrayList<>();
            awaitEvent(
                    dialer, dialerEvents, PeerEvent.Connected.class,
                    event -> event.linkId() == linkId
            );
            PeerEvent.Connected accepted = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Connected.class, event -> true
            );

            assertTrue(dialer.send(linkId, 2, new byte[]{1, 0, 0, 0}));
            Thread.sleep(20);
            acceptor.drain(16, acceptorEvents::add);
            assertTrue(
                    acceptorEvents.stream().noneMatch(e -> e instanceof PeerEvent.Received),
                    "inbound peer frame was not delayed"
            );
            PeerEvent.Received received = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Received.class, event -> event.channel() == 2
            );
            assertArrayEquals(new byte[]{1, 0, 0, 0}, received.recordBytes());

            inbound.set(0);
            outbound.set(0);
            acceptorEvents.clear();
            assertTrue(dialer.send(linkId, 3, new byte[]{1, 0, 0, 0}));
            awaitEvent(
                    acceptor, acceptorEvents, PeerEvent.Received.class,
                    event -> event.channel() == 3
            );
            assertTrue(acceptor.send(accepted.linkId(), 4, new byte[]{1, 0, 0, 0}));
            awaitEvent(
                    dialer, dialerEvents, PeerEvent.Received.class,
                    event -> event.channel() == 4
            );
        }
        finally
        {
            dialer.close();
            acceptor.close();
        }
    }

    @Test
    void rawVarint21HandshakeRejectsBadVersionAndLengthThenAcceptsFrames() throws Exception
    {
        PeerLinkManager acceptor = new PeerLinkManager();
        try
        {
            int port = acceptor.listen(0, "127.0.0.1");
            assertTrue(port > 0);

            try (Socket badVersion = connectRaw(port))
            {
                writeFrame(badVersion.getOutputStream(), new byte[]{0, 0, 0, 0});
                assertEquals(-1, readFrameOrEof(badVersion.getInputStream()));
            }
            try (Socket badLength = connectRaw(port))
            {
                writeFrame(badLength.getOutputStream(), new byte[]{0, 0, 0});
                assertEquals(-1, readFrameOrEof(badLength.getInputStream()));
            }
            await(() -> acceptor.rejectedHandshakeCount() == 2, "two rejected handshakes");
            assertTrue(acceptor.isListening());
            List<PeerEvent> events = new ArrayList<>();
            acceptor.drain(16, events::add);
            assertTrue(events.isEmpty());

            try (Socket socket = connectRaw(port))
            {
                OutputStream out = socket.getOutputStream();
                writeFrame(out, handshakeBytes());
                PeerEvent.Connected connected = awaitEvent(
                        acceptor, events,
                        PeerEvent.Connected.class, event -> true
                );
                assertEquals(0x7f000001, connected.ipv4());

                // Invalid frame length/channel are bounded and dropped without breaking the link.
                writeFrame(out, new byte[]{2, 0, 0, 0});
                byte[] oversized = new byte[PeerProtocol.MAX_FRAME_BYTES + 1];
                oversized[0] = 2;
                writeFrame(out, oversized);
                writeFrame(out, new byte[]{5, 1, 0, 0, 0});
                await(() -> acceptor.invalidFrameCount() == 3, "three invalid frames");

                writeFrame(out, new byte[]{4, 1, 0, 0, 0});
                PeerEvent.Received received = awaitEvent(
                        acceptor, events,
                        PeerEvent.Received.class, event -> event.channel() == 4
                );
                assertArrayEquals(new byte[]{1, 0, 0, 0}, received.recordBytes());
                assertTrue(events.stream().noneMatch(e -> e instanceof PeerEvent.Received r
                                                          && r.channel() != 4));
            }
        }
        finally
        {
            acceptor.close();
        }
    }

    @Test
    void corruptVarintClosesOnlyThatConnectionAndLeavesListenerUsable() throws Exception
    {
        PeerLinkManager acceptor = new PeerLinkManager();
        try
        {
            int port = acceptor.listen(0, "127.0.0.1");
            assertTrue(port > 0);

            try (Socket malformed = connectRaw(port))
            {
                malformed.getOutputStream().write(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80});
                malformed.getOutputStream().flush();
                assertEquals(-1, readFrameOrEof(malformed.getInputStream()));
            }
            await(() -> acceptor.transportErrorCount() > 0, "decoder failure counted");
            assertTrue(acceptor.isListening());

            try (Socket socket = connectRaw(port))
            {
                writeFrame(socket.getOutputStream(), handshakeBytes());
                List<PeerEvent> events = new ArrayList<>();
                PeerEvent.Connected connected = awaitEvent(
                        acceptor, events,
                        PeerEvent.Connected.class, event -> true
                );
                assertTrue(connected.port() > 0);
                writeFrame(socket.getOutputStream(), new byte[]{2, 1, 0, 0, 0});
                PeerEvent.Received received = awaitEvent(
                        acceptor, events,
                        PeerEvent.Received.class, event -> true
                );
                assertArrayEquals(new byte[]{1, 0, 0, 0}, received.recordBytes());
            }
        }
        finally
        {
            acceptor.close();
        }
    }

    @Test
    void failedDialEmitsClosedWithoutThrowing() throws Exception
    {
        PeerLinkManager manager = new PeerLinkManager();
        try
        {
            int closedPort;
            try (ServerSocket socket = new ServerSocket(0))
            {
                closedPort = socket.getLocalPort();
            }
            long pair = 42L;
            int linkId = manager.dial(pair, 0x7f000001, closedPort);
            assertTrue(linkId > 0);
            List<PeerEvent> events = new ArrayList<>();
            PeerEvent.Closed closed = awaitEvent(
                    manager, events, PeerEvent.Closed.class,
                    event -> event.linkId() == linkId
            );
            assertEquals(pair, closed.pair());
            assertFalse(closed.graceful());
            assertFalse(manager.isOpen(linkId));
            assertFalse(manager.send(linkId, 2, new byte[]{1, 0, 0, 0}));
            assertTrue(manager.dialFailureCount() > 0);

            int invalidPortLink = manager.dial(pair, 0x7f000001, -1);
            PeerEvent.Closed invalidClosed = awaitEvent(
                    manager, events,
                    PeerEvent.Closed.class, event -> event.linkId() == invalidPortLink
            );
            assertFalse(invalidClosed.graceful());
        }
        finally
        {
            manager.close();
        }
    }

    @Test
    void hangupAndCloseEmitSingleClosedAndReleaseResources()
    {
        PeerLinkManager acceptor = new PeerLinkManager();
        PeerLinkManager dialer = new PeerLinkManager();
        try
        {
            int port = acceptor.listen(0, "127.0.0.1");
            int linkId = dialer.dial(7L, 0x7f000001, port);
            List<PeerEvent> dialerEvents = new ArrayList<>();
            List<PeerEvent> acceptorEvents = new ArrayList<>();
            awaitEvent(
                    dialer, dialerEvents, PeerEvent.Connected.class,
                    event -> event.linkId() == linkId
            );
            PeerEvent.Connected accepted = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Connected.class, event -> true
            );

            assertTrue(dialer.hangup(linkId));
            assertFalse(dialer.send(linkId, 2, new byte[]{1, 0, 0, 0}));
            PeerEvent.Closed localClosed = awaitEvent(
                    dialer, dialerEvents,
                    PeerEvent.Closed.class, event -> event.linkId() == linkId
            );
            assertTrue(localClosed.graceful());
            assertFalse(dialer.hangup(linkId));
            PeerEvent.Closed remoteClosed = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Closed.class, event -> event.linkId() == accepted.linkId()
            );
            assertEquals(accepted.linkId(), remoteClosed.linkId());
            assertFalse(acceptor.isOpen(accepted.linkId()));

            int secondLink = dialer.dial(8L, 0x7f000001, port);
            awaitEvent(
                    dialer, dialerEvents, PeerEvent.Connected.class,
                    event -> event.linkId() == secondLink
            );
            PeerEvent.Connected secondAccepted = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Connected.class, event -> true
            );

            acceptor.close();
            assertTrue(acceptor.isClosed());
            assertFalse(acceptor.isListening());
            assertEquals(0, acceptor.port());
            assertEquals(0, acceptor.listen(0));
            assertEquals(0, acceptor.dial(9L, 0x7f000001, port));
            acceptor.close(); // idempotent

            PeerEvent.Closed secondClosed = awaitEvent(
                    acceptor, acceptorEvents,
                    PeerEvent.Closed.class, event -> event.linkId() == secondAccepted.linkId()
            );
            assertTrue(secondClosed.graceful());
            PeerEvent.Closed peerSide = awaitEvent(
                    dialer, dialerEvents,
                    PeerEvent.Closed.class, event -> event.linkId() == secondLink
            );
            assertFalse(acceptor.send(secondAccepted.linkId(), 2, new byte[]{1, 0, 0, 0}));
            assertNotNull(peerSide);
            // The first Closed event was already consumed by awaitEvent above; no duplicate arrived.
            assertEquals(
                    0, acceptorEvents.stream()
                                     .filter(e -> e instanceof PeerEvent.Closed c && c.linkId() == accepted.linkId())
                                     .count()
            );
        }
        finally
        {
            dialer.close();
            acceptor.close();
        }
    }

    @Test
    void inboxOverflowIsBoundedAndOwnerThreadDrainIsolatesSinkFailures() throws Exception
    {
        PeerLinkManager acceptor = new PeerLinkManager(2);
        try
        {
            int port = acceptor.listen(0, "127.0.0.1");
            try (Socket socket = connectRaw(port))
            {
                OutputStream out = socket.getOutputStream();
                writeFrame(out, handshakeBytes());
                await(() -> acceptor.eventPendingCount() == 1, "connected event queued");
                for (int i = 0; i < 12; i++)
                {
                    writeFrame(out, new byte[]{2, 1, (byte) i, 0, 0});
                }
                await(() -> acceptor.eventDroppedCount() >= 11, "bounded queue overflow drops");
                assertEquals(2, acceptor.eventPendingCount());
                assertEquals(2, acceptor.eventOfferedCount());
                assertTrue(acceptor.isOpen(acceptor.drain(1).get(0).linkId()));

                // Drain the remaining queued event into a throwing sink; it is isolated/counted.
                int processed = acceptor.drain(
                        8, event ->
                        {
                            throw new RuntimeException("isolated owner sink failure");
                        }
                );
                assertEquals(1, processed);
                assertEquals(1, acceptor.eventErrorCount());

                // New frames still arrive through the same link and can be drained normally.
                writeFrame(out, new byte[]{3, 1, 0, 0, 0});
                writeFrame(out, new byte[]{4, 1, 0, 0, 0});
                await(() -> acceptor.eventPendingCount() == 2, "two new events queued");
                List<PeerEvent> drained = new ArrayList<>();
                assertEquals(2, acceptor.drainAll(drained::add));
                assertEquals(2, drained.size());

                // Off-owner-thread drain is refused.
                java.util.concurrent.atomic.AtomicReference<Throwable> offThreadFailure =
                        new java.util.concurrent.atomic.AtomicReference<>();
                Thread offThread = new Thread(
                        () ->
                        {
                            try
                            {
                                acceptor.drain(1);
                            }
                            catch (Throwable failure)
                            {
                                offThreadFailure.set(failure);
                            }
                        }, "peer-off-owner-test"
                );
                offThread.start();
                offThread.join(5_000);
                assertFalse(offThread.isAlive());
                assertTrue(offThreadFailure.get() instanceof IllegalStateException);
            }
        }
        finally
        {
            acceptor.close();
        }
    }

    private static Socket connectRaw(int port) throws IOException
    {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(3_000);
        socket.setTcpNoDelay(true);
        return socket;
    }

    private static byte[] handshakeBytes()
    {
        return new byte[]{
                (byte) (PeerProtocol.PEER_VERSION >>> 24),
                (byte) (PeerProtocol.PEER_VERSION >>> 16),
                (byte) (PeerProtocol.PEER_VERSION >>> 8),
                (byte) PeerProtocol.PEER_VERSION
        };
    }

    private static void writeFrame(OutputStream out, byte[] frame) throws IOException
    {
        writeVarInt(out, frame.length);
        out.write(frame);
        out.flush();
    }

    private static void writeVarInt(OutputStream out, int value) throws IOException
    {
        int current = value;
        while ((current & ~0x7F) != 0)
        {
            out.write((current & 0x7F) | 0x80);
            current >>>= 7;
        }
        out.write(current);
    }

    private static int readFrameOrEof(InputStream in) throws IOException
    {
        try
        {
            return in.read();
        }
        catch (SocketTimeoutException timeout)
        {
            fail("timed out waiting for peer connection to close");
            return 0;
        }
    }

    private static <T extends PeerEvent> T awaitEvent(PeerLinkManager manager,
                                                      List<PeerEvent> retained, Class<T> type, Predicate<T> predicate)
    {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        while (System.nanoTime() < deadline)
        {
            manager.drain(64, retained::add);
            for (int i = 0; i < retained.size(); i++)
            {
                PeerEvent event = retained.get(i);
                if (type.isInstance(event))
                {
                    T typed = type.cast(event);
                    if (predicate.test(typed))
                    {
                        retained.remove(i);
                        return typed;
                    }
                }
            }
            sleepBriefly();
        }
        fail("timed out waiting for " + type.getSimpleName() + "; retained=" + retained
             + " pending=" + manager.pendingCount() + " errors=" + manager.errorCount()
             + " invalidFrames=" + manager.invalidFrameCount());
        return null;
    }

    private static void await(BooleanSupplier condition, String description)
    {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() >= deadline)
                fail("timed out waiting for " + description);
            sleepBriefly();
        }
    }

    private static void sleepBriefly()
    {
        try
        {
            Thread.sleep(2);
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            fail("interrupted while waiting", interrupted);
        }
    }
}
