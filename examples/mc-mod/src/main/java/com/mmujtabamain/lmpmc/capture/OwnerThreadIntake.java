package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Non-blocking hand-off from capture/worker threads to the Minecraft owner thread.
 * <p>
 * Any thread may {@link #offer(PacketSnapshot)}, but snapshots may only be consumed through
 * {@link #drain(int, Consumer)} on the thread that created this intake. Native core calls belong in that drain sink
 * (directly or through {@link OwnerThreadCapturePump}); worker threads must never create or call native handles.
 */
public final class OwnerThreadIntake
{
    private final Thread ownerThread;
    private final ArrayBlockingQueue<PacketSnapshot> queue;
    private final AtomicLong offered = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong processed = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();

    public OwnerThreadIntake(int capacity)
    {
        this(capacity, Thread.currentThread());
    }

    public OwnerThreadIntake(int capacity, Thread ownerThread)
    {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    /** Enqueue from any thread; never blocks. Overflows are dropped and counted. */
    public boolean offer(PacketSnapshot snapshot)
    {
        Objects.requireNonNull(snapshot, "snapshot");
        if (queue.offer(snapshot))
        {
            offered.incrementAndGet();
            return true;
        }
        dropped.incrementAndGet();
        return false;
    }

    public void requireOwnerThread()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("capture intake must be drained on the owner thread");
    }

    /**
     * Drains at most {@code max} snapshots in FIFO order on the owner thread. Exceptions from the sink are isolated per
     * snapshot and counted.
     *
     * @return number of snapshots processed (including ones whose sink threw)
     */
    public int drain(int max, Consumer<PacketSnapshot> sink)
    {
        requireOwnerThread();
        Objects.requireNonNull(sink, "sink");
        if (max <= 0) return 0;
        int count = 0;
        while (count < max)
        {
            PacketSnapshot snapshot = queue.poll();
            if (snapshot == null) break;
            try
            {
                sink.accept(snapshot);
            }
            catch (Throwable ignored)
            {
                errors.incrementAndGet();
            }
            processed.incrementAndGet();
            count++;
        }
        return count;
    }

    public int drainAll(Consumer<PacketSnapshot> sink)
    {
        requireOwnerThread();
        Objects.requireNonNull(sink, "sink");
        int total = 0;
        while (true)
        {
            int count = drain(Integer.MAX_VALUE, sink);
            if (count == 0) break;
            total += count;
        }
        return total;
    }

    public Thread ownerThread()
    {
        return ownerThread;
    }

    public int pendingCount()
    {
        return queue.size();
    }

    public long offeredCount()
    {
        return offered.get();
    }

    public long droppedCount()
    {
        return dropped.get();
    }

    public long processedCount()
    {
        return processed.get();
    }

    public long errorCount()
    {
        return errors.get();
    }
}
