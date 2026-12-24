package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.CaptureMiddleware;
import com.mmujtabamain.lmpmc.capture.ConnectionTap;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.WireFlow;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;

/**
 * Read-only hook entry points called by the Connection mixin at inbound/outbound HEAD.
 * Nothing here cancels, mutates, delays or reorders a packet, and capture failures are swallowed.
 */
public final class ConnectionCaptureHooks
{
    private static volatile CaptureMiddleware middleware;
    private static volatile boolean enabled;

    private ConnectionCaptureHooks() { }

    public static void install(CaptureMiddleware captureMiddleware)
    {
        middleware = captureMiddleware;
        enabled = captureMiddleware != null && captureMiddleware.isEnabled();
    }

    public static boolean isEnabled()
    {
        return enabled;
    }

    public static void setEnabled(boolean value)
    {
        enabled = value;
        CaptureMiddleware current = middleware;
        if (current != null) current.setEnabled(value);
    }

    public static void attach(Connection connection, int captureMask)
    {
        try
        {
            attachInternal(connection, captureMask);
        }
        catch (Throwable ignored)
        {
            // Capture lifecycle must never disturb join handling.
        }
    }

    public static void detach(Connection connection)
    {
        if (connection == null) return;
        try
        {
            ConnectionTapHolder holder = (ConnectionTapHolder) connection;
            ConnectionTap tap = holder.lmp$captureTap();
            if (tap == null) return;
            holder.lmp$captureTap(null);
            CaptureMiddleware current = middleware;
            if (current != null) current.detach(tap);
            else tap.close();
        }
        catch (Throwable ignored)
        {
            // Capture lifecycle must never disturb disconnect handling.
        }
    }

    private static void attachInternal(Connection connection, int captureMask)
    {
        CaptureMiddleware current = middleware;
        if (current == null || connection == null) return;
        ConnectionTapHolder holder = (ConnectionTapHolder) connection;
        ConnectionTap previous = holder.lmp$captureTap();
        if (previous != null) current.detach(previous);
        holder.lmp$captureTap(current.attach(captureMask));
    }

    public static void onInbound(Connection connection, Packet<?> packet)
    {
        if (!enabled) return;
        ConnectionTap tap = null;
        try
        {
            tap = ((ConnectionTapHolder) connection).lmp$captureTap();
            if (tap == null || !tap.capturesInbound() || tap.isClosed()) return;
            WireFlow flow = toWireFlow(connection.getReceiving());
            PacketSnapshot snapshot = MinecraftSnapshotFactory.create(
                tap.connectionId(), tap.nextSequence(), flow, packet);
            tap.offer(snapshot);
        }
        catch (Throwable ignored)
        {
            if (tap != null) tap.recordCaptureError();
        }
    }

    public static void onOutbound(Connection connection, Packet<?> packet)
    {
        if (!enabled) return;
        ConnectionTap tap = null;
        try
        {
            tap = ((ConnectionTapHolder) connection).lmp$captureTap();
            if (tap == null || !tap.capturesOutbound() || tap.isClosed()) return;
            WireFlow flow = toWireFlow(connection.getSending());
            PacketSnapshot snapshot = MinecraftSnapshotFactory.create(
                tap.connectionId(), tap.nextSequence(), flow, packet);
            tap.offer(snapshot);
        }
        catch (Throwable ignored)
        {
            if (tap != null) tap.recordCaptureError();
        }
    }

    public static void onDisconnected(Connection connection)
    {
        try
        {
            detach(connection);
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
