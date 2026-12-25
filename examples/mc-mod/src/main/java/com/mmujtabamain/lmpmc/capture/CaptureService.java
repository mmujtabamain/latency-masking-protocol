package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/**
 * Dedicated async worker for all per-connection capture queues.
 * <p>
 * The worker drains each tap FIFO so per-connection order is preserved, and isolates exceptions per snapshot so one bad
 * handler cannot stop later snapshots or other connections.
 */
public final class CaptureService implements AutoCloseable
{
    private final SnapshotHandler handler;
    private final int perConnectionCapacity;
    private final CopyOnWriteArrayList<ConnectionTap> taps = new CopyOnWriteArrayList<>();
    private final AtomicBoolean workPending = new AtomicBoolean(true);
    private final Thread worker;
    private volatile boolean running = true;

    public CaptureService(SnapshotHandler handler, int perConnectionCapacity, String workerName)
    {
        this.handler = Objects.requireNonNull(handler, "handler");
        if (perConnectionCapacity <= 0) throw new IllegalArgumentException("perConnectionCapacity must be positive");
        this.perConnectionCapacity = perConnectionCapacity;
        this.worker = new Thread(this::runLoop, workerName);
        this.worker.setDaemon(true);
        this.worker.start();
    }

    ConnectionTap createTap(long connectionId, int captureMask)
    {
        ConnectionTap tap = new ConnectionTap(this, connectionId, captureMask, perConnectionCapacity);
        taps.add(tap);
        signal();
        return tap;
    }

    void removeTap(ConnectionTap tap)
    {
        taps.remove(tap);
        tap.close();
    }

    int activeTapCount()
    {
        int count = 0;
        for (ConnectionTap tap : taps) if (!tap.isClosed()) count++;
        return count;
    }

    void signal()
    {
        if (workPending.compareAndSet(false, true)) LockSupport.unpark(worker);
    }

    Thread workerThread()
    {
        return worker;
    }

    private void runLoop()
    {
        while (running)
        {
            boolean didWork = false;
            for (ConnectionTap tap : taps)
            {
                if (!running) break;
                if (tap.isClosed()) continue;
                PacketSnapshot snapshot = tap.poll();
                if (snapshot == null) continue;
                didWork = true;
                deliver(tap, snapshot);
            }

            if (didWork) continue;

            workPending.set(false);
            if (hasQueuedWork())
            {
                workPending.set(true);
                continue;
            }
            LockSupport.park(this);
            Thread.interrupted();
        }
    }

    private boolean hasQueuedWork()
    {
        for (ConnectionTap tap : taps)
            if (!tap.isClosed() && tap.pendingCount() > 0) return true;
        return false;
    }

    private void deliver(ConnectionTap tap, PacketSnapshot snapshot)
    {
        if (tap.isClosed() || !running)
        {
            tap.recordDropped();
            return;
        }
        try
        {
            handler.accept(snapshot);
            tap.recordDelivered();
        }
        catch (Throwable ignored)
        {
            // Capture must never break gameplay or stop the worker; isolate per snapshot.
            tap.recordDeliveryError();
        }
    }

    @Override
    public void close()
    {
        running = false;
        workPending.set(true);
        LockSupport.unpark(worker);
        for (ConnectionTap tap : taps) tap.close();
        taps.clear();
        try
        {
            worker.join(2_000);
            if (worker.isAlive())
            {
                worker.interrupt();
                worker.join(2_000);
            }
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
    }
}
