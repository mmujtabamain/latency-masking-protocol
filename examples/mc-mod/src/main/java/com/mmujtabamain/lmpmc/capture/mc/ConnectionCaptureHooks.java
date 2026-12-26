package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.*;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

/**
 * Read-only hook entry points called by the Connection mixin at inbound/outbound HEAD. Nothing here cancels, mutates,
 * delays or reorders a packet, and capture failures are swallowed.
 * <p>
 * Client and server pipelines are independent channels: each connection binding remembers its owning middleware, so
 * installing, toggling, detaching or closing one side never affects the other side (including in an integrated
 * server).
 */
public final class ConnectionCaptureHooks
{
    private static final CaptureRouter ROUTER = new CaptureRouter();
    private static volatile boolean enabled;

    private ConnectionCaptureHooks() { }

    /** Legacy client-side install; equivalent to {@link #install(CaptureSide, CaptureMiddleware)} with CLIENT. */
    public static void install(CaptureMiddleware captureMiddleware)
    {
        install(CaptureSide.CLIENT, captureMiddleware);
    }

    public static void install(CaptureSide side, CaptureMiddleware captureMiddleware)
    {
        ROUTER.install(side, captureMiddleware);
        enabled = ROUTER.anyEnabled();
    }

    public static void uninstall(CaptureSide side, CaptureMiddleware captureMiddleware)
    {
        ROUTER.uninstall(side, captureMiddleware);
        enabled = ROUTER.anyEnabled();
    }

    public static boolean isEnabled()
    {
        return ROUTER.isEnabled(CaptureSide.CLIENT);
    }

    public static boolean isEnabled(CaptureSide side)
    {
        return ROUTER.isEnabled(side);
    }

    public static boolean isAnyEnabled()
    {
        return enabled;
    }

    public static void setEnabled(boolean value)
    {
        setEnabled(CaptureSide.CLIENT, value);
    }

    public static void setEnabled(CaptureSide side, boolean value)
    {
        ROUTER.setEnabled(side, value);
        enabled = ROUTER.anyEnabled();
    }

    /** Legacy client-side attach. */
    public static void attach(Connection connection, int captureMask)
    {
        attach(connection, CaptureSide.CLIENT, captureMask);
    }

    public static CaptureBinding attach(Connection connection, CaptureSide side, int captureMask)
    {
        try
        {
            CaptureMiddleware current = ROUTER.middleware(side);
            if (current == null || connection == null) return null;
            CaptureBinding binding = new CaptureBinding(
                    current, current.attach(captureMask),
                    PlayerIdentity.NONE
            );
            attach(connection, binding);
            return binding;
        }
        catch (Throwable ignored)
        {
            // Capture lifecycle must never disturb join handling.
            return null;
        }
    }

    public static CaptureBinding binding(Connection connection)
    {
        if (connection == null) return null;
        try
        {
            return ((ConnectionTapHolder) connection).lmp$captureBinding();
        }
        catch (Throwable ignored)
        {
            return null;
        }
    }

    /** Attaches a pre-bound player tap, returning the previous binding if there was one. */
    public static CaptureBinding attach(Connection connection, CaptureBinding binding)
    {
        if (connection == null || binding == null) return null;
        try
        {
            ConnectionTapHolder holder = (ConnectionTapHolder) connection;
            CaptureBinding previous = holder.lmp$captureBinding();
            if (previous == binding) return null;
            holder.lmp$captureBinding(binding);
            if (previous != null) previous.release();
            return previous;
        }
        catch (Throwable ignored)
        {
            // Capture lifecycle must never disturb join handling; do not leak the fresh tap.
            try
            {
                binding.release();
            }
            catch (Throwable ignoredRelease)
            {
                // Best-effort cleanup only.
            }
            return null;
        }
    }

    public static void detach(Connection connection)
    {
        detachAny(connection);
    }

    /** Detaches a connection, releasing only the middleware that owns its binding. */
    public static CaptureBinding detachAny(Connection connection)
    {
        if (connection == null) return null;
        try
        {
            ConnectionTapHolder holder = (ConnectionTapHolder) connection;
            CaptureBinding binding = holder.lmp$captureBinding();
            if (binding == null) return null;
            holder.lmp$captureBinding(null);
            binding.release();
            return binding;
        }
        catch (Throwable ignored)
        {
            // Capture lifecycle must never disturb disconnect handling.
            return null;
        }
    }

    /** Detaches only if the connection still holds {@code expected}, protecting the other side. */
    public static boolean detach(Connection connection, CaptureBinding expected)
    {
        if (connection == null || expected == null) return false;
        try
        {
            ConnectionTapHolder holder = (ConnectionTapHolder) connection;
            if (holder.lmp$captureBinding() != expected) return false;
            holder.lmp$captureBinding(null);
            expected.release();
            return true;
        }
        catch (Throwable ignored)
        {
            return false;
        }
    }

    /** Detaches only a binding whose owning middleware is installed for {@code side}. */
    public static boolean detachMatching(Connection connection, CaptureSide side)
    {
        if (connection == null || side == null) return false;
        try
        {
            ConnectionTapHolder holder = (ConnectionTapHolder) connection;
            CaptureBinding binding = holder.lmp$captureBinding();
            if (binding == null || binding.middleware() != ROUTER.middleware(side)) return false;
            holder.lmp$captureBinding(null);
            binding.release();
            return true;
        }
        catch (Throwable ignored)
        {
            return false;
        }
    }

    public static void onInbound(Connection connection, Packet<?> packet)
    {
        if (!enabled) return;
        ConnectionTap tap = null;
        try
        {
            CaptureBinding binding = ((ConnectionTapHolder) connection).lmp$captureBinding();
            if (binding == null) return;
            tap = binding.tap();
            if (!binding.middleware().isEnabled() || tap.isClosed() || !tap.capturesInbound()) return;
            WireFlow flow = toWireFlow(connection.getReceiving());
            PacketSnapshot snapshot = MinecraftSnapshotFactory.create(
                    binding.playerIdentity(),
                    tap.connectionId(), tap.nextSequence(), flow, packet
            );
            binding.middleware().capture(tap, snapshot);
        }
        catch (Throwable ignored)
        {
            if (tap != null) tap.recordCaptureError();
        }
    }

    private static volatile java.util.function.Consumer<PacketSnapshot> clientSent;

    public static void onClientSent(java.util.function.Consumer<PacketSnapshot> listener)
    {
        clientSent = listener;
    }

    public static void afterSend(PacketSnapshot snapshot)
    {
        var listener = clientSent;
        if (listener != null && snapshot != null) listener.accept(snapshot);
    }

    public static PacketSnapshot onOutbound(Connection connection, Packet<?> packet)
    {
        if (!enabled) return null;
        ConnectionTap tap = null;
        try
        {
            CaptureBinding binding = ((ConnectionTapHolder) connection).lmp$captureBinding();
            if (binding == null) return null;
            tap = binding.tap();
            if (!binding.middleware().isEnabled() || tap.isClosed() || !tap.capturesOutbound()) return null;
            WireFlow flow = toWireFlow(connection.getSending());
            PacketSnapshot snapshot = MinecraftSnapshotFactory.create(
                    binding.playerIdentity(),
                    tap.connectionId(), tap.nextSequence(), flow, packet
            );
            binding.middleware().capture(tap, snapshot);
            if (flow == WireFlow.SERVERBOUND && !(snapshot instanceof PacketSnapshot.CustomPayload)
                    && binding.middleware() == ROUTER.middleware(CaptureSide.CLIENT)) return snapshot;
        }
        catch (Throwable ignored)
        {
            if (tap != null) tap.recordCaptureError();
        }
        return null;
    }

    public static void onDisconnected(Connection connection)
    {
        try
        {
            detachAny(connection);
        }
        catch (Throwable ignored)
        {
            // Teardown capture must never disturb vanilla disconnect handling.
        }
    }

    private static WireFlow toWireFlow(PacketFlow flow)
    {
        return flow == PacketFlow.SERVERBOUND ? WireFlow.SERVERBOUND : WireFlow.CLIENTBOUND;
    }
}
