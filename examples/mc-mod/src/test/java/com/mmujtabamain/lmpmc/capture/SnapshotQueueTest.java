package com.mmujtabamain.lmpmc.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SnapshotQueueTest
{
    @Test
    void offerIsBoundedNonBlockingAndCountsOverflowDrops()
    {
        SnapshotQueue queue = new SnapshotQueue(3);
        assertEquals(3, queue.capacity());

        for (int i = 1; i <= 3; i++)
        {
            assertTrue(queue.offer(new PacketSnapshot.Generic(1, i, WireFlow.SERVERBOUND, "test")));
        }
        assertEquals(3, queue.size());
        assertEquals(0, queue.droppedCount());

        assertFalse(queue.offer(new PacketSnapshot.Generic(1, 4, WireFlow.SERVERBOUND, "test")));
        assertFalse(queue.offer(new PacketSnapshot.Generic(1, 5, WireFlow.SERVERBOUND, "test")));
        assertEquals(2, queue.droppedCount());
        assertEquals(3, queue.size());
    }

    @Test
    void pollPreservesFifoOrder()
    {
        SnapshotQueue queue = new SnapshotQueue(8);
        for (int i = 1; i <= 8; i++)
            queue.offer(new PacketSnapshot.Generic(1, i, WireFlow.SERVERBOUND, "test"));

        for (int i = 1; i <= 8; i++)
            assertEquals(i, queue.poll().sequence());
        assertNull(queue.poll());
    }

    @Test
    void clearCountsPendingSnapshotsAsDropped()
    {
        SnapshotQueue queue = new SnapshotQueue(4);
        for (int i = 1; i <= 3; i++)
            queue.offer(new PacketSnapshot.Generic(1, i, WireFlow.SERVERBOUND, "test"));

        queue.clearAndCountDropped();

        assertEquals(0, queue.size());
        assertEquals(3, queue.droppedCount());
    }
}
