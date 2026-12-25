package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded non-blocking FIFO queue. A full queue never waits for the consumer: the snapshot is dropped and the gap/drop
 * counter is incremented instead.
 */
public final class SnapshotQueue
{
    private final ArrayBlockingQueue<PacketSnapshot> queue;
    private final int capacity;
    private final AtomicLong dropped = new AtomicLong();

    public SnapshotQueue(int capacity)
    {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    public int capacity()
    {
        return capacity;
    }

    public int size()
    {
        return queue.size();
    }

    public boolean offer(PacketSnapshot snapshot)
    {
        Objects.requireNonNull(snapshot, "snapshot");
        if (queue.offer(snapshot)) return true;
        dropped.incrementAndGet();
        return false;
    }

    public PacketSnapshot poll()
    {
        return queue.poll();
    }

    /** Drops and counts everything still queued (used when a connection detaches). */
    public void clearAndCountDropped()
    {
        while (queue.poll() != null) dropped.incrementAndGet();
    }

    /** Number of snapshots dropped because the bounded queue was full. */
    public long droppedCount()
    {
        return dropped.get();
    }
}
