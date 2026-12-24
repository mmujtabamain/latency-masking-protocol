package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.capture.CaptureMask;
import com.mmujtabamain.lmpmc.capture.CaptureMiddleware;
import com.mmujtabamain.lmpmc.capture.DuplicateGate;
import com.mmujtabamain.lmpmc.capture.OwnerThreadCapturePump;
import com.mmujtabamain.lmpmc.capture.OwnerThreadIntake;
import com.mmujtabamain.lmpmc.capture.PreHandleGate;
import com.mmujtabamain.lmpmc.capture.mc.ConnectionCaptureHooks;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.network.Connection;

/**
 * Client wiring for the read-only capture seam. Only outgoing (serverbound) capture is attached on
 * the client connection in this branch; server-side capture lives independently in ServerCapture.
 */
public final class ClientCapture
{
    public static final int CONNECTION_QUEUE_CAPACITY = 256;
    public static final int OWNER_INTAKE_CAPACITY = 4096;
    public static final int DRAIN_BUDGET_PER_TICK = 256;

    private static CaptureMiddleware middleware;
    private static OwnerThreadIntake intake;
    private static OwnerThreadCapturePump pump;

    private ClientCapture() { }

    public static synchronized void init()
    {
        if (middleware != null) return;

        OwnerThreadIntake ownerIntake = new OwnerThreadIntake(OWNER_INTAKE_CAPACITY, Thread.currentThread());
        // Policy gates belong to the owner-thread pump, never to the packet tap.
        OwnerThreadCapturePump ownerPump = new OwnerThreadCapturePump(ownerIntake,
            DuplicateGate.NONE, PreHandleGate.NONE,
            // Later integration calls the owner-thread native core here.
            snapshot -> { });
        CaptureMiddleware capture = new CaptureMiddleware(ownerIntake::offer,
            CONNECTION_QUEUE_CAPACITY, "lmp-capture-worker", true);

        intake = ownerIntake;
        pump = ownerPump;
        middleware = capture;
        ConnectionCaptureHooks.install(capture);

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
            ConnectionCaptureHooks.attach(handler.getConnection(), CaptureMask.OUTBOUND));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
            ConnectionCaptureHooks.detach(handler.getConnection()));
        ClientTickEvents.END_CLIENT_TICK.register(client ->
            ownerPump.drain(DRAIN_BUDGET_PER_TICK));
    }

    public static void attach(Connection connection)
    {
        ConnectionCaptureHooks.attach(connection, CaptureMask.OUTBOUND);
    }

    public static void detach(Connection connection)
    {
        ConnectionCaptureHooks.detach(connection);
    }

    public static boolean isCaptureEnabled()
    {
        return ConnectionCaptureHooks.isEnabled();
    }

    public static void setCaptureEnabled(boolean enabled)
    {
        ConnectionCaptureHooks.setEnabled(enabled);
    }

    static CaptureMiddleware middleware()
    {
        return middleware;
    }

    static OwnerThreadIntake intake()
    {
        return intake;
    }

    static OwnerThreadCapturePump pump()
    {
        return pump;
    }
}
