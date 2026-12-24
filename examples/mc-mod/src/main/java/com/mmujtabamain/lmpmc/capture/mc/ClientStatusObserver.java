package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Read-only owner-thread tracker for local player status stream-4 elements.
 *
 * <p>Accepts only the bounded primitive/byte encoding of the local living flags and the
 * main/off-hand stacks. Encoded stacks over 60 bytes are omitted by the caller (never truncated);
 * empty hand encodings are valid one-byte values. Publishes only when the normalized status
 * changes.</p>
 */
public final class ClientStatusObserver
{
    private final Thread ownerThread;
    private final Consumer<CaptureObservation> sink;
    private CaptureObservation.Status last;
    private final AtomicLong samples = new AtomicLong();
    private final AtomicLong published = new AtomicLong();
    private final AtomicLong unchanged = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();

    public ClientStatusObserver(Consumer<CaptureObservation> sink)
    {
        this(sink, Thread.currentThread());
    }

    public ClientStatusObserver(Consumer<CaptureObservation> sink, Thread ownerThread)
    {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    }

    public boolean observe(int livingFlags, OwnedBytes mainHand, OwnedBytes offHand)
    {
        requireOwnerThread();
        samples.incrementAndGet();
        CaptureObservation.Status current;
        try
        {
            current = new CaptureObservation.Status(livingFlags, mainHand, offHand);
        }
        catch (IllegalArgumentException | NullPointerException ignored)
        {
            rejected.incrementAndGet();
            return false;
        }
        if (current.equals(last))
        {
            unchanged.incrementAndGet();
            return false;
        }
        last = current;
        sink.accept(current);
        published.incrementAndGet();
        return true;
    }

    public void reset()
    {
        requireOwnerThread();
        last = null;
    }

    public CaptureObservation.Status lastPublished()
    {
        return last;
    }

    public void requireOwnerThread()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("client status observer must run on the owner thread");
    }

    public long sampleCount()
    {
        return samples.get();
    }

    public long publishedCount()
    {
        return published.get();
    }

    public long unchangedCount()
    {
        return unchanged.get();
    }

    public long rejectedCount()
    {
        return rejected.get();
    }
}
