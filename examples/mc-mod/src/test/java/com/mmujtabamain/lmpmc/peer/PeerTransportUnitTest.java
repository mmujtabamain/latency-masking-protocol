package com.mmujtabamain.lmpmc.peer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PeerTransportUnitTest
{
    @Test
    void frameValidatesBoundsAndOwnsItsBytes()
    {
        byte[] source = { 1, 2, 3, 4 };
        PeerFrame frame = new PeerFrame(3, source);
        source[0] = 99;
        assertArrayEquals(new byte[] { 1, 2, 3, 4 }, frame.recordBytes());
        byte[] copy = frame.recordBytes();
        copy[1] = 88;
        assertArrayEquals(new byte[] { 1, 2, 3, 4 }, frame.recordBytes());
        assertEquals(3, frame.channel());
        assertEquals(4, frame.recordLength());
        assertEquals(5, frame.encodedLength());
        assertArrayEquals(new byte[] { 3, 1, 2, 3, 4 }, frame.encodedBytes());
        assertEquals(frame, PeerFrame.decode(frame.encodedBytes()));

        assertThrows(IllegalArgumentException.class, () -> new PeerFrame(-1, source));
        assertThrows(IllegalArgumentException.class, () -> new PeerFrame(5, source));
        assertThrows(IllegalArgumentException.class, () -> new PeerFrame(0, new byte[3]));
        assertThrows(IllegalArgumentException.class,
            () -> new PeerFrame(0, new byte[PeerProtocol.PACKET_CEILING + 1]));
        assertThrows(IllegalArgumentException.class, () -> PeerFrame.decode(new byte[4]));
        assertThrows(IllegalArgumentException.class,
            () -> PeerFrame.decode(new byte[PeerProtocol.MAX_FRAME_BYTES + 1]));
        assertThrows(IllegalArgumentException.class,
            () -> PeerFrame.decode(new byte[] { 5, 1, 0, 0, 0 }));
    }

    @Test
    void receivedEventIsImmutableAndRejectsInvalidFields()
    {
        PeerEvent.Received received = new PeerEvent.Received(7, 2, new OwnedBytes(new byte[] { 1, 0, 0, 0 }));
        assertEquals(7, received.linkId());
        assertEquals(7, received.link());
        assertEquals(2, received.channel());
        assertEquals(4, received.recordLength());
        assertArrayEquals(new byte[] { 1, 0, 0, 0 }, received.recordBytes());
        assertEquals(new PeerFrame(2, new byte[] { 1, 0, 0, 0 }), received.frame());
        assertThrows(IllegalArgumentException.class,
            () -> new PeerEvent.Received(1, 5, new OwnedBytes(new byte[] { 1, 0, 0, 0 })));
        assertThrows(IllegalArgumentException.class,
            () -> new PeerEvent.Received(1, 0, new OwnedBytes(new byte[3])));
    }

    @Test
    void inboxIsBoundedOwnerThreadedAndIsolatesSinkFailures() throws Exception
    {
        PeerEventInbox inbox = new PeerEventInbox(2, Thread.currentThread());
        assertTrue(inbox.offer(new PeerEvent.Closed(1)));
        assertTrue(inbox.offer(new PeerEvent.Closed(2)));
        assertFalse(inbox.offer(new PeerEvent.Closed(3)));
        assertEquals(2, inbox.pendingCount());
        assertEquals(2, inbox.offeredCount());
        assertEquals(1, inbox.droppedCount());

        AtomicReference<Throwable> offThread = new AtomicReference<>();
        Thread other = new Thread(() ->
        {
            try
            {
                inbox.drain(1);
            }
            catch (Throwable failure)
            {
                offThread.set(failure);
            }
        }, "peer-test-off-owner");
        other.start();
        other.join(5_000);
        assertTrue(offThread.get() instanceof IllegalStateException);

        List<PeerEvent> delivered = new ArrayList<>();
        int processed = inbox.drain(2, event ->
        {
            delivered.add(event);
            throw new RuntimeException("isolated sink failure");
        });
        assertEquals(2, processed);
        assertEquals(2, delivered.size());
        assertEquals(2, inbox.processedCount());
        assertEquals(2, inbox.errorCount());
        assertNull(inbox.poll());
        assertNotNull(new PeerEvent.Connected(4, 9L, 0x7f000001, 12345));
    }
}
