package com.mmujtabamain.lmpmc.capture;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Toggleable capture middleware. The hook checks the volatile enabled flag before touching any per-connection tap;
 * attach/detach manage per-connection queues on top of one async worker.
 */
public final class CaptureMiddleware implements AutoCloseable
{
    private final CaptureService service;
    private final AtomicLong nextConnectionId = new AtomicLong();
    private volatile boolean enabled;

    public CaptureMiddleware(SnapshotHandler handler, int perConnectionQueueCapacity, String workerName,
                             boolean initiallyEnabled)
    {
        this.service = new CaptureService(handler, perConnectionQueueCapacity, workerName);
        this.enabled = initiallyEnabled;
    }

    public boolean isEnabled()
    {
        return enabled;
    }

    public void setEnabled(boolean enabled)
    {
        this.enabled = enabled;
    }

    public ConnectionTap attach(int captureMask)
    {
        return service.createTap(nextConnectionId.incrementAndGet(), captureMask);
    }

    public void detach(ConnectionTap tap)
    {
        if (tap != null) service.removeTap(tap);
    }

    /** Core capture entry used by hooks and tests. Returns whether the snapshot was queued. */
    public boolean capture(ConnectionTap tap, PacketSnapshot snapshot)
    {
        if (!enabled || tap == null) return false;
        return tap.offer(snapshot);
    }

    public int activeConnections()
    {
        return service.activeTapCount();
    }

    Thread workerThread()
    {
        return service.workerThread();
    }

    @Override
    public void close()
    {
        enabled = false;
        service.close();
    }
}
