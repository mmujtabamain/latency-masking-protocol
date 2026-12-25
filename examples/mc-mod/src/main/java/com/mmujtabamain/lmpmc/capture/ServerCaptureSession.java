package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * Minecraft-free server capture lifecycle: one middleware, owner-thread intake and owner-thread pump per server run.
 * Starting/stopping a server replaces the whole session, which guarantees taps, queues and the worker thread from an
 * earlier run cannot leak into the next one.
 */
public final class ServerCaptureSession implements AutoCloseable
{
    public static final int DEFAULT_CONNECTION_QUEUE_CAPACITY = 256;
    public static final int DEFAULT_OWNER_INTAKE_CAPACITY = 4096;
    public static final int DEFAULT_DRAIN_BUDGET_PER_TICK = 256;
    public static final String DEFAULT_WORKER_NAME = "lmp-server-capture-worker";

    private final OwnerThreadIntake intake;
    private final OwnerThreadCapturePump pump;
    private final CaptureMiddleware middleware;
    private final Thread ownerThread;
    private volatile boolean closed;

    public ServerCaptureSession(Thread ownerThread, Consumer<PacketSnapshot> ownerSink)
    {
        this(
                ownerThread, DEFAULT_CONNECTION_QUEUE_CAPACITY, DEFAULT_OWNER_INTAKE_CAPACITY,
                DEFAULT_WORKER_NAME, ownerSink
        );
    }

    public ServerCaptureSession(Thread ownerThread, int connectionQueueCapacity, int ownerIntakeCapacity,
                                String workerName, Consumer<PacketSnapshot> ownerSink)
    {
        this.ownerThread = Objects.requireNonNull(ownerThread, "ownerThread");
        Objects.requireNonNull(ownerSink, "ownerSink");
        this.intake = new OwnerThreadIntake(ownerIntakeCapacity, ownerThread);
        // Explicit owner-thread policy gates, never in the tap.
        SnapshotPolicyGates gates = new SnapshotPolicyGates();
        this.pump = new OwnerThreadCapturePump(intake, gates, gates, ownerSink);
        this.middleware = new CaptureMiddleware(intake::offer, connectionQueueCapacity, workerName, true);
    }

    /** Binds a new player identity to a fresh both-direction tap for this session. */
    public CaptureBinding attach(int captureMask, PlayerIdentity playerIdentity)
    {
        Objects.requireNonNull(playerIdentity, "playerIdentity");
        if (closed) return null;
        ConnectionTap tap = middleware.attach(captureMask);
        return new CaptureBinding(middleware, tap, playerIdentity);
    }

    /** Detaches only bindings owned by this session. */
    public boolean detach(CaptureBinding binding)
    {
        if (binding == null || binding.middleware() != middleware) return false;
        binding.release();
        return true;
    }

    /** Must be called on the owner thread; delegates through the explicit policy gates. */
    public int drain(int max)
    {
        return pump.drain(max);
    }

    public int drainTickBudget()
    {
        return pump.drain(DEFAULT_DRAIN_BUDGET_PER_TICK);
    }

    public CaptureMiddleware middleware()
    {
        return middleware;
    }

    public OwnerThreadIntake intake()
    {
        return intake;
    }

    public OwnerThreadCapturePump pump()
    {
        return pump;
    }

    public Thread ownerThread()
    {
        return ownerThread;
    }

    public boolean isClosed()
    {
        return closed;
    }

    public int activeConnections()
    {
        return middleware.activeConnections();
    }

    @Override
    public void close()
    {
        if (closed) return;
        closed = true;
        middleware.close();
    }
}
