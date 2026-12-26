package com.mmujtabamain.lmpmc.peer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Bounded non-blocking hand-off from Netty threads to the owner thread for immutable peer events.
 * <p>
 * Any thread may {@link #offer(PeerEvent)}; overflow drops the newest event and increments a counter without blocking
 * the network thread. Draining requires the owner thread and isolates exceptions per event.
 */
public final class PeerEventInbox
{
    private final Thread ownerThread;
    private final ArrayBlockingQueue<PeerEvent> queue;
    private final int capacity;
    private final AtomicLong offered = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong processed = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();

    public PeerEventInbox(int capacity)
    {
        this(capacity, Thread.currentThread());
    }

    public PeerEventInbox(int capacity, Thread ownerThread)
    {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        this.queue = new ArrayBlockingQueue<>(capacity);
    }

    public boolean offer(PeerEvent event)
    {
        Objects.requireNonNull(event, "event");
        if (queue.offer(event))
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
            throw new IllegalStateException("peer events must be drained on the owner thread");
    }

    public int drain(int max, Consumer<PeerEvent> sink)
    {
        requireOwnerThread();
        Objects.requireNonNull(sink, "sink");
        if (max <= 0) return 0;
        int count = 0;
        while (count < max)
        {
            PeerEvent event = queue.poll();
            if (event == null) break;
            try
            {
                sink.accept(event);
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

    public int drainAll(Consumer<PeerEvent> sink)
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

    public List<PeerEvent> drain(int max)
    {
        requireOwnerThread();
        List<PeerEvent> events = new ArrayList<>(Math.max(0, Math.min(max, capacity)));
        if (max <= 0) return events;
        while (events.size() < max)
        {
            PeerEvent event = queue.poll();
            if (event == null) break;
            events.add(event);
            processed.incrementAndGet();
        }
        return events;
    }

    public List<PeerEvent> drainAll()
    {
        requireOwnerThread();
        List<PeerEvent> events = new ArrayList<>(queue.size());
        queue.drainTo(events);
        processed.addAndGet(events.size());
        return events;
    }

    /** Polls one event on the owner thread; returns null when empty. */
    public PeerEvent poll()
    {
        requireOwnerThread();
        PeerEvent event = queue.poll();
        if (event != null) processed.incrementAndGet();
        return event;
    }

    public Thread ownerThread()
    {
        return ownerThread;
    }

    public int capacity()
    {
        return capacity;
    }

    public int pendingCount()
    {
        return queue.size();
    }

    public int size()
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
