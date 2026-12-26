package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-connection capture state. The hook thread only assigns a sequence, builds a snapshot and calls
 * {@link #offer(PacketSnapshot)}, which is always non-blocking.
 */
public final class ConnectionTap
{
    private final CaptureService service;
    private final long connectionId;
    private final int captureMask;
    private final SnapshotQueue queue;
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong captured = new AtomicLong();
    private final AtomicLong delivered = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private volatile boolean closed;

    ConnectionTap(CaptureService service, long connectionId, int captureMask, int capacity)
    {
        this.service = Objects.requireNonNull(service, "service");
        this.connectionId = connectionId;
        this.captureMask = captureMask;
        this.queue = new SnapshotQueue(capacity);
    }

    public long connectionId()
    {
        return connectionId;
    }

    public int captureMask()
    {
        return captureMask;
    }

    public boolean capturesInbound()
    {
        return (captureMask & CaptureMask.INBOUND) != 0;
    }

    public boolean capturesOutbound()
    {
        return (captureMask & CaptureMask.OUTBOUND) != 0;
    }

    public boolean isClosed()
    {
        return closed;
    }

    /** Assigns the next per-connection sequence number; gaps reveal dropped snapshots. */
    public long nextSequence()
    {
        return sequence.incrementAndGet();
    }

    public boolean offer(PacketSnapshot snapshot)
    {
        if (closed) return false;
        if (!queue.offer(snapshot)) return false;
        captured.incrementAndGet();
        service.signal();
        return true;
    }

    public int pendingCount()
    {
        return queue.size();
    }

    public long droppedCount()
    {
        return queue.droppedCount();
    }

    public long capturedCount()
    {
        return captured.get();
    }

    public long deliveredCount()
    {
        return delivered.get();
    }

    public long errorCount()
    {
        return errors.get();
    }

    public void recordCaptureError()
    {
        errors.incrementAndGet();
    }

    public Stats stats()
    {
        return new Stats(captured.get(), delivered.get(), queue.droppedCount(), errors.get());
    }

    /** Detaches local capture state; pending snapshots are dropped and counted. */
    public void close()
    {
        closed = true;
        queue.clearAndCountDropped();
    }

    PacketSnapshot poll()
    {
        return queue.poll();
    }

    void recordDelivered()
    {
        delivered.incrementAndGet();
    }

    void recordDeliveryError()
    {
        errors.incrementAndGet();
    }

    void recordDropped()
    {
        queue.clearAndCountDropped();
    }

    public record Stats(long captured, long delivered, long dropped, long errors) { }
}
