package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.CaptureBinding;
import com.mmujtabamain.lmpmc.capture.CaptureMask;
import com.mmujtabamain.lmpmc.capture.CaptureSide;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.PlayerIdentity;
import com.mmujtabamain.lmpmc.capture.ServerCaptureSession;
import com.mmujtabamain.lmpmc.mixin.ServerCommonPacketListenerImplAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * Server-side read-only capture lifecycle.
 *
 * Each server run gets a fresh {@link ServerCaptureSession} (middleware, worker, owner intake and
 * owner pump). Play join attaches a both-direction tap bound to an immutable {@link PlayerIdentity}
 * snapshot; play disconnect and connection teardown release the binding from its owning middleware.
 * The owner pump is drained only on the server thread each server tick, and server stop closes the
 * session and releases all tracked bindings so repeated integrated-server start/stop cannot leak.
 *
 * The owner-thread sink below is the documented extension point for the future native server core;
 * this branch intentionally calls no JNI or native code.
 */
public final class ServerCapture
{
    public static final int CONNECTION_QUEUE_CAPACITY =
        ServerCaptureSession.DEFAULT_CONNECTION_QUEUE_CAPACITY;
    public static final int OWNER_INTAKE_CAPACITY =
        ServerCaptureSession.DEFAULT_OWNER_INTAKE_CAPACITY;
    public static final int DRAIN_BUDGET_PER_TICK =
        ServerCaptureSession.DEFAULT_DRAIN_BUDGET_PER_TICK;
    public static final String WORKER_NAME = ServerCaptureSession.DEFAULT_WORKER_NAME;

    private static final Object LOCK = new Object();
    private static final ConcurrentHashMap<Connection, CaptureBinding> ATTACHED =
        new ConcurrentHashMap<>();
    private static volatile ServerCaptureSession session;
    private static volatile ServerCaptureObserver observer;
    private static boolean registered;

    private ServerCapture() { }

    /** Installs the owner-thread extension sink; pass null to uninstall. */
    public static void setObserver(ServerCaptureObserver newObserver)
    {
        observer = newObserver;
    }

    private static void notifyObserver(java.util.function.Consumer<ServerCaptureObserver> action)
    {
        ServerCaptureObserver current = observer;
        if (current == null) return;
        try
        {
            action.accept(current);
        }
        catch (Throwable ignored)
        {
            // LMP wiring must never disturb capture lifecycle.
        }
    }

    /** Registers Fabric lifecycle/play/tick listeners once per JVM. */
    public static void register()
    {
        synchronized (LOCK)
        {
            if (registered) return;
            registered = true;
        }

        ServerLifecycleEvents.SERVER_STARTING.register(server -> startSession());
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> stopSession());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> stopSession());
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onPlayJoin(handler));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> onPlayDisconnect(handler));
        ServerTickEvents.END_SERVER_TICK.register(ServerCapture::onServerTick);
    }

    private static void startSession()
    {
        synchronized (LOCK)
        {
            stopLocked();
            ServerCaptureSession created = new ServerCaptureSession(Thread.currentThread(),
                CONNECTION_QUEUE_CAPACITY, OWNER_INTAKE_CAPACITY, WORKER_NAME,
                ServerCapture::acceptOwnerSnapshot);
            session = created;
            ConnectionCaptureHooks.install(CaptureSide.SERVER, created.middleware());
        }
        notifyObserver(ServerCaptureObserver::onSessionStart);
    }

    private static void stopSession()
    {
        synchronized (LOCK)
        {
            stopLocked();
        }
    }

    private static void stopLocked()
    {
        notifyObserver(ServerCaptureObserver::onSessionStop);
        ServerCaptureSession current = session;
        session = null;

        List<Map.Entry<Connection, CaptureBinding>> bindings = new ArrayList<>(ATTACHED.entrySet());
        ATTACHED.clear();
        for (Map.Entry<Connection, CaptureBinding> entry : bindings)
            ConnectionCaptureHooks.detach(entry.getKey(), entry.getValue());

        if (current != null)
        {
            ConnectionCaptureHooks.uninstall(CaptureSide.SERVER, current.middleware());
            current.close();
        }
    }

    private static void onPlayJoin(ServerGamePacketListenerImpl handler)
    {
        ServerCaptureSession current = session;
        if (current == null) return;
        try
        {
            ServerPlayer player = handler.getPlayer();
            if (player == null) return;
            Connection connection =
                ((ServerCommonPacketListenerImplAccessor) handler).lmp$captureConnection();
            if (connection == null) return;

            // Copy immutable identity once on the server thread; hooks never look up the player.
            PlayerIdentity identity = new PlayerIdentity(player.getId(), player.getUUID().toString());
            CaptureBinding binding = current.attach(CaptureMask.BOTH, identity);
            if (binding == null) return;

            CaptureBinding previous = ConnectionCaptureHooks.attach(connection, binding);
            if (ConnectionCaptureHooks.binding(connection) != binding)
            {
                current.detach(binding);
                return;
            }
            if (previous != null) ATTACHED.remove(connection, previous);
            ATTACHED.put(connection, binding);
            notifyObserver(obs -> obs.onPlayerJoin(player, connection));
        }
        catch (Throwable ignored)
        {
            // Capture lifecycle must never disturb player join handling.
        }
    }

    private static void onPlayDisconnect(ServerGamePacketListenerImpl handler)
    {
        try
        {
            Connection connection =
                ((ServerCommonPacketListenerImplAccessor) handler).lmp$captureConnection();
            if (connection == null) return;
            ServerPlayer player = handler.getPlayer();
            if (player != null) notifyObserver(obs -> obs.onPlayerDisconnect(player, connection));
            CaptureBinding tracked = ATTACHED.remove(connection);
            if (tracked != null)
            {
                ConnectionCaptureHooks.detach(connection, tracked);
            }
            else
            {
                // channelInactive may already have detached the connection; ensure only a server
                // binding is released if it somehow remains.
                ConnectionCaptureHooks.detachMatching(connection, CaptureSide.SERVER);
            }
        }
        catch (Throwable ignored)
        {
            // Capture lifecycle must never disturb disconnect handling.
        }
    }

    private static void onServerTick(MinecraftServer server)
    {
        ServerCaptureSession current = session;
        if (current == null) return;
        try
        {
            current.drain(DRAIN_BUDGET_PER_TICK);
        }
        catch (Throwable ignored)
        {
            // Capture must never break the server tick loop.
        }
        notifyObserver(obs -> obs.onServerTick(server));
    }

    /**
     * Owner-thread sink extension point for the future native server core. Invoked only on the
     * server thread through OwnerThreadCapturePump, after explicit duplicate/pre-handle gates.
     */
    private static void acceptOwnerSnapshot(PacketSnapshot snapshot)
    {
        notifyObserver(obs -> obs.onOwnerSnapshot(snapshot));
    }

    public static boolean isRegistered()
    {
        return registered;
    }

    public static ServerCaptureSession currentSession()
    {
        return session;
    }

    public static int activeSessionConnections()
    {
        ServerCaptureSession current = session;
        return current == null ? 0 : current.activeConnections();
    }
}
