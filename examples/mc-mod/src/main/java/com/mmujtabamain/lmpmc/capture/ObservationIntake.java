package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Bounded owner-thread hand-off for observer-produced preview elements.
 *
 * <p>Unlike packet snapshots, observations are only produced on the client owner thread by the
 * read-only observers, but the same non-blocking offer/drain and owner-thread drain contract is kept so later LMP
 * policy wiring stays on the owner thread.</p>
 */
public final class ObservationIntake
{
    private final Thread ownerThread;
    private final ArrayBlockingQueue<CaptureObservation> queue;
    private final AtomicLong offered = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong processed = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();

    public ObservationIntake(int capacity)
    {
        this(capacity, Thread.currentThread());
    }

    public ObservationIntake(int capacity, Thread ownerThread)
    {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    /** Enqueue without blocking; overflow is dropped and counted. */
    public boolean offer(CaptureObservation observation)
    {
        Objects.requireNonNull(observation, "observation");
        if (queue.offer(observation))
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
            throw new IllegalStateException("observations must be drained on the owner thread");
    }

    public int drain(int max, Consumer<CaptureObservation> sink)
    {
        requireOwnerThread();
        Objects.requireNonNull(sink, "sink");
        if (max <= 0) return 0;
        int count = 0;
        while (count < max)
        {
            CaptureObservation observation = queue.poll();
            if (observation == null) break;
            try
            {
                sink.accept(observation);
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

    public int drainAll(Consumer<CaptureObservation> sink)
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

    /** Drops all pending observations (e.g. on disconnect/level change) and counts them. */
    public int clear()
    {
        int count = 0;
        while (queue.poll() != null)
        {
            dropped.incrementAndGet();
            count++;
        }
        return count;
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
