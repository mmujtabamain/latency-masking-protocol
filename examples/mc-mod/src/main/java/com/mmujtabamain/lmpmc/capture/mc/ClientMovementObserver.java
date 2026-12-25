package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Read-only owner-thread tracker for local player movement/status stream-1 elements.
 *
 * <p>The client glue samples the local player after vanilla's tick/movement update; this class
 * only compares the primitive sample with the last published one, rejects non-finite samples and emits an immutable
 * element on change. It never reads or writes gameplay state.</p>
 */
public final class ClientMovementObserver
{
    private final Thread ownerThread;
    private final Consumer<CaptureObservation> sink;
    private CaptureObservation.Movement last;
    private final AtomicLong samples = new AtomicLong();
    private final AtomicLong published = new AtomicLong();
    private final AtomicLong unchanged = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();
    private final AtomicLong suppressed = new AtomicLong();

    public ClientMovementObserver(Consumer<CaptureObservation> sink)
    {
        this(sink, Thread.currentThread());
    }

    public ClientMovementObserver(Consumer<CaptureObservation> sink, Thread ownerThread)
    {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
    }

    public boolean observe(double x, double y, double z, float yRot, float xRot, float headYaw,
                           boolean onGround, boolean sneaking, boolean sprinting, boolean swimming, boolean fallFlying)
    {
        requireOwnerThread();
        samples.incrementAndGet();
        CaptureObservation.Movement current;
        try
        {
            current = new CaptureObservation.Movement(
                    x, y, z, yRot, xRot, headYaw, onGround,
                    sneaking, sprinting, swimming, fallFlying
            );
        }
        catch (IllegalArgumentException ignored)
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

    /**
     * Sets the baseline to the supplied pose without publishing it. Used after an authoritative local
     * correction/respawn so preview publication resumes only on the next real movement.
     */
    public void syncBaseline(double x, double y, double z, float yRot, float xRot, float headYaw,
                             boolean onGround, boolean sneaking, boolean sprinting, boolean swimming, boolean fallFlying)
    {
        requireOwnerThread();
        try
        {
            last = new CaptureObservation.Movement(
                    x, y, z, yRot, xRot, headYaw, onGround,
                    sneaking, sprinting, swimming, fallFlying
            );
            suppressed.incrementAndGet();
        }
        catch (IllegalArgumentException ignored)
        {
            rejected.incrementAndGet();
        }
    }

    public void reset()
    {
        requireOwnerThread();
        last = null;
    }

    public CaptureObservation.Movement lastPublished()
    {
        return last;
    }

    public void requireOwnerThread()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("client movement observer must run on the owner thread");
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

    public long suppressedCount()
    {
        return suppressed.get();
    }
}
