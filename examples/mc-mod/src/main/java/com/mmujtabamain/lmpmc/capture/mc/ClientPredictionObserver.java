package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Read-only owner-thread tracker for the first outermost vanilla block-state prediction per
 * {@code BlockStatePredictionHandler} sequence.
 *
 * <p>The client mixin reports only the outermost {@code ClientLevel.setBlock} return for the
 * current prediction sequence. This tracker keeps at most one pending change per sequence, ignores nested/secondary
 * updates in the same sequence, skips block-entity states before they can enter the owner queue, removes pending
 * entries on {@code ClientboundBlockChangedAck}, and expires unacked entries after a bounded number of client
 * ticks.</p>
 */
public final class ClientPredictionObserver
{
    public static final int DEFAULT_MAX_PENDING = 64;
    public static final int DEFAULT_TTL_TICKS = 100;

    private final Thread ownerThread;
    private final Consumer<CaptureObservation> sink;
    private final int maxPending;
    private final int ttlTicks;
    private final LinkedHashMap<Integer, Pending> pending = new LinkedHashMap<>();
    private int lastAcceptedSequence = Integer.MIN_VALUE;
    private long tick;
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong skippedBlockEntity = new AtomicLong();
    private final AtomicLong ignoredSecondary = new AtomicLong();
    private final AtomicLong acknowledged = new AtomicLong();
    private final AtomicLong expired = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();

    public ClientPredictionObserver(Consumer<CaptureObservation> sink)
    {
        this(sink, Thread.currentThread(), DEFAULT_MAX_PENDING, DEFAULT_TTL_TICKS);
    }

    public ClientPredictionObserver(Consumer<CaptureObservation> sink, Thread ownerThread)
    {
        this(sink, ownerThread, DEFAULT_MAX_PENDING, DEFAULT_TTL_TICKS);
    }

    public ClientPredictionObserver(Consumer<CaptureObservation> sink, Thread ownerThread,
                                    int maxPending, int ttlTicks)
    {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        if (maxPending <= 0) throw new IllegalArgumentException("maxPending must be positive");
        if (ttlTicks <= 0) throw new IllegalArgumentException("ttlTicks must be positive");
        this.maxPending = maxPending;
        this.ttlTicks = ttlTicks;
    }

    /**
     * Records the result of the outermost predicted setBlock call. At most the first outer call for a sequence is
     * considered; later calls with the same (or older) sequence are ignored.
     */
    public boolean observeOutermostPredictedBlock(int sequence, long blockPos, int blockStateId,
                                                  boolean hasBlockEntity)
    {
        requireOwnerThread();
        if (sequence <= 0 || blockStateId < 0)
        {
            rejected.incrementAndGet();
            return false;
        }
        if (sequence <= lastAcceptedSequence)
        {
            ignoredSecondary.incrementAndGet();
            return false;
        }
        lastAcceptedSequence = sequence;
        if (hasBlockEntity)
        {
            skippedBlockEntity.incrementAndGet();
            return false;
        }
        accepted.incrementAndGet();
        if (pending.size() >= maxPending)
        {
            Iterator<Integer> oldest = pending.keySet().iterator();
            if (oldest.hasNext())
            {
                oldest.next();
                oldest.remove();
                expired.incrementAndGet();
            }
        }
        pending.put(sequence, new Pending(sequence, blockPos, blockStateId, tick));
        return true;
    }

    /** Only release the prediction when the matching vanilla action has actually been sent. */
    public void sent(int sequence)
    {
        requireOwnerThread();
        Pending entry = pending.remove(sequence);
        if (entry != null)
            sink.accept(new CaptureObservation.PredictedBlock(entry.blockPos(),
                    entry.blockStateId(), sequence));
    }

    /** Advances the observer clock and drops unacknowledged predictions older than the TTL. */
    public int tick()
    {
        requireOwnerThread();
        tick++;
        int removed = 0;
        Iterator<Pending> iterator = pending.values().iterator();
        while (iterator.hasNext())
        {
            Pending entry = iterator.next();
            if (tick - entry.createdTick() > ttlTicks)
            {
                iterator.remove();
                removed++;
                expired.incrementAndGet();
            }
        }
        return removed;
    }

    /** Resolves/clears sequences up to and including the server's block-change acknowledgement. */
    public int acknowledge(int ackSequence)
    {
        requireOwnerThread();
        if (ackSequence <= 0) return 0;
        int removed = 0;
        Iterator<Pending> iterator = pending.values().iterator();
        while (iterator.hasNext())
        {
            Pending entry = iterator.next();
            if (entry.sequence() <= ackSequence)
            {
                iterator.remove();
                removed++;
                acknowledged.incrementAndGet();
            }
        }
        return removed;
    }

    /** Clears all pending/local sequence state (respawn, level change, disconnect). */
    public void reset()
    {
        requireOwnerThread();
        pending.clear();
        lastAcceptedSequence = Integer.MIN_VALUE;
        tick = 0;
    }

    public int pendingCount()
    {
        return pending.size();
    }

    public void requireOwnerThread()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("client prediction observer must run on the owner thread");
    }

    public long acceptedCount()
    {
        return accepted.get();
    }

    public long skippedBlockEntityCount()
    {
        return skippedBlockEntity.get();
    }

    public long ignoredSecondaryCount()
    {
        return ignoredSecondary.get();
    }

    public long acknowledgedCount()
    {
        return acknowledged.get();
    }

    public long expiredCount()
    {
        return expired.get();
    }

    public long rejectedCount()
    {
        return rejected.get();
    }

    private record Pending(int sequence, long blockPos, int blockStateId, long createdTick) { }
}
