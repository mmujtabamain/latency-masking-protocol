package com.mmujtabamain.lmpmc.server;

import com.mmujtabamain.lmpmc.LmpMc;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.mc.ServerCapture;
import com.mmujtabamain.lmpmc.capture.mc.ServerCaptureObserver;
import com.mmujtabamain.lmpmc.lmp.*;
import com.mmujtabamain.lmpmc.mixin.ConnectionAccessor;
import com.mmujtabamain.lmpmc.mixin.ServerCommonPacketListenerImplAccessor;
import com.mmujtabamain.lmpmc.natives.LmpConfig;
import com.mmujtabamain.lmpmc.natives.NativeLoader;
import com.mmujtabamain.lmpmc.net.DelayHandler;
import io.netty.channel.Channel;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Common server entrypoint glue for the reduced LMP direct-preview coordination surface.
 *
 * <p>One {@link LmpServerSession} exists per server run and is driven only on the server thread
 * from the server capture owner pump and tick hook. Inbound {@code lmp-netplay:lmp} / {@code lmp-netplay:seq} records
 * are consumed from the captured immutable snapshots; outbound records are drained to the connected player's typed
 * {@link LmpPayload}.</p>
 */
public final class ServerLmp
{
    private static final AtomicLong runCounter = new AtomicLong();
    private static final AtomicLong nativeUnavailable = new AtomicLong();
    private static final AtomicLong joins = new AtomicLong();
    private static final AtomicLong disconnects = new AtomicLong();
    private static final AtomicLong snapshots = new AtomicLong();
    private static final AtomicLong inboundLmp = new AtomicLong();
    private static final AtomicLong inboundSeq = new AtomicLong();
    private static final AtomicLong inboundInvalid = new AtomicLong();
    private static final AtomicLong outboundSendFailures = new AtomicLong();
    private static final AtomicLong tickFailures = new AtomicLong();
    private static final AtomicLong observerFailures = new AtomicLong();
    private static final AtomicLong timingFailures = new AtomicLong();

    private static boolean registered;
    private static volatile MinecraftServer activeServer;
    private static volatile LmpServerSession session;
    private static volatile int appliedProcessingDelayMs;
    private static final Map<Integer, PlayerHandle> byEntityId = new HashMap<>();
    private static final Map<Integer, PlayerHandle> byConnId = new HashMap<>();
    private static final Map<Connection, PlayerHandle> byConnection = new HashMap<>();
    private static final Set<Long> tracking = new HashSet<>();

    private ServerLmp() { }

    private record PlayerHandle(int connId, ServerPlayer player, Connection connection,
                                int entityId, String uuid)
    {
    }

    /** Installs the server capture observer and typed payload receivers once per JVM. */
    public static synchronized void register()
    {
        if (registered) return;
        registered = true;
        ServerCapture.setObserver(new Observer());
        // Registration consumes the typed play payloads in both directions; the actual record
        // intake/ordering runs on the server thread from immutable capture snapshots.
        ServerPlayNetworking.registerGlobalReceiver(
                LmpPayload.TYPE, (payload, context) ->
                {
                    // Intentionally empty: captured owner-thread snapshot path feeds the core in order.
                }
        );
        ServerPlayNetworking.registerGlobalReceiver(
                LmpSeqPayload.TYPE, (payload, context) ->
                {
                    // Intentionally empty: captured owner-thread snapshot path tracks upstream sequences.
                }
        );
        // Simulated processing delay is installed for every player independently of native
        // availability and of the capture observer; clients also receive the live delay for HUD.
        ServerLifecycleEvents.SERVER_STARTED.register(server -> activeServer = server);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> activeServer = null);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
                                                 {
                                                     activeServer = server;
                                                     installDelay(handler);
                                                     sendServerDelay(handler.getPlayer());
                                                 });
        // Minecraft entity tracking is the ground truth for who should see whose previews.
        // Clientbound player spawn packets can be bundled, so do not infer this from capture.
        EntityTrackingEvents.START_TRACKING.register((entity, viewer) ->
                                                             onTrackingChange(entity, viewer, true));
        EntityTrackingEvents.STOP_TRACKING.register((entity, viewer) ->
                                                            onTrackingChange(entity, viewer, false));
    }

    private static long trackingPair(int publisherEntityId, int viewerEntityId)
    {
        return ((long) publisherEntityId << 32) | (viewerEntityId & 0xFFFF_FFFFL);
    }

    private static void onTrackingChange(Entity entity, ServerPlayer viewer, boolean start)
    {
        if (!(entity instanceof ServerPlayer publisher) || viewer == null
            || publisher == viewer) return;
        int publisherId = publisher.getId();
        int viewerId = viewer.getId();
        long key = trackingPair(publisherId, viewerId);
        if (start) tracking.add(key);
        else tracking.remove(key);
        LmpServerSession current = session;
        if (current == null || !current.isOwnerThread()) return;
        if (!byEntityId.containsKey(publisherId) || !byEntityId.containsKey(viewerId)) return;
        try
        {
            long now = LmpTime.monotonicMicros();
            if (start)
            {
                current.onAddEntity(viewerId, publisherId, now);
            }
            else
            {
                current.onRemoveEntities(viewerId, new int[]{publisherId}, now);
            }
        }
        catch (Throwable failure)
        {
            observerFailures.incrementAndGet();
        }
    }

    private static void replayTracking(LmpServerSession current)
    {
        if (current == null || !current.isOwnerThread()) return;
        long now = LmpTime.monotonicMicros();
        for (long key : new ArrayList<>(tracking))
        {
            int publisherId = (int) (key >> 32);
            int viewerId = (int) key;
            if (!byEntityId.containsKey(publisherId) || !byEntityId.containsKey(viewerId))
                continue;
            try
            {
                current.onAddEntity(viewerId, publisherId, now);
            }
            catch (Throwable failure)
            {
                observerFailures.incrementAndGet();
            }
        }
    }

    private static void dropTrackingFor(int entityId)
    {
        tracking.removeIf(key -> (int) (key >> 32) == entityId
                                 || (int) (long) key == entityId);
    }

    private static void sendServerDelay(ServerPlayer player)
    {
        if (player == null) return;
        try
        {
            if (!ServerPlayNetworking.canSend(player, ServerDelayPayload.TYPE)) return;
            ServerPlayNetworking.send(
                    player,
                    new ServerDelayPayload(ServerSettingsHolder.get().processingDelayMs)
            );
        }
        catch (Throwable ignored)
        {
            // HUD status sync must never disturb join or config handling.
        }
    }

    private static void broadcastServerDelay()
    {
        MinecraftServer server = activeServer;
        if (server == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers())
        {
            sendServerDelay(player);
        }
    }

    private static void installDelay(ServerGamePacketListenerImpl handler)
    {
        try
        {
            Connection connection =
                    ((ServerCommonPacketListenerImplAccessor) handler).lmp$captureConnection();
            if (connection == null || connection.isMemoryConnection()) return;
            Channel channel = ((ConnectionAccessor) connection).lmp$channel();
            if (channel == null || channel.pipeline().get(DelayHandler.NAME) != null) return;
            channel.pipeline().addFirst(
                    DelayHandler.NAME, new DelayHandler(
                            new DelayHandler.Direction(
                                    () -> ServerSettingsHolder.get().processingDelayMs), null
                    )
            );
        }
        catch (Throwable failure)
        {
            LmpMc.LOGGER.warn(
                    "LMP MC: could not install server processing delay: {}",
                    failure.toString()
            );
        }
    }

    private static final class Observer implements ServerCaptureObserver
    {
        @Override
        public void onSessionStart()
        {
            stopSession("restart");
            try
            {
                if (!NativeLoader.isAvailable())
                {
                    nativeUnavailable.incrementAndGet();
                    LmpMc.LOGGER.warn("LMP server preview disabled: {}", NativeLoader.failureReason());
                    return;
                }
                long seed = System.nanoTime() ^ (runCounter.incrementAndGet() * 0x9E3779B97F4A7C15L);
                long run = Math.max(1L, seed & 0xffffffffL);
                LmpServerSession created = new LmpServerSession(
                        LmpConfig.defaults(), run,
                        ServerLmp::sendOutbound
                );
                session = created;
                applyTiming(created, ServerSettingsHolder.get().processingDelayMs, false);
                LmpMc.LOGGER.info(
                        "LMP server preview coordination started (run {}, processing delay {} ms)",
                        run, ServerSettingsHolder.get().processingDelayMs
                );
            }
            catch (Throwable failure)
            {
                observerFailures.incrementAndGet();
                LmpMc.LOGGER.warn("LMP server preview failed to start: {}", failure.toString());
            }
        }

        @Override
        public void onSessionStop()
        {
            stopSession("server-stop");
        }

        @Override
        public void onPlayerJoin(ServerPlayer player, Connection connection)
        {
            LmpServerSession current = session;
            if (current == null) return;
            try
            {
                if (!current.isOwnerThread()) return;
                int entityId = player.getId();
                if (byEntityId.containsKey(entityId)) return;
                int ipv4 = 0;
                int port = 0;
                try
                {
                    SocketAddress remote = connection.getRemoteAddress();
                    if (remote instanceof InetSocketAddress socketAddress)
                    {
                        port = socketAddress.getPort();
                        InetAddress address = socketAddress.getAddress();
                        if (address instanceof Inet4Address v4)
                        {
                            byte[] bytes = v4.getAddress();
                            ipv4 = ((bytes[0] & 0xFF) << 24) | ((bytes[1] & 0xFF) << 16)
                                   | ((bytes[2] & 0xFF) << 8) | (bytes[3] & 0xFF);
                        }
                    }
                }
                catch (Throwable ignored)
                {
                    // Loopback/in-memory addresses may not expose an Inet4Address; 0 falls back.
                }
                String uuid = player.getUUID() == null ? "" : player.getUUID().toString();
                int connId = current.connect(
                        entityId, uuid, ipv4, port,
                        LmpTime.monotonicMicros()
                );
                if (connId <= 0)
                {
                    observerFailures.incrementAndGet();
                    return;
                }
                PlayerHandle handle = new PlayerHandle(connId, player, connection, entityId, uuid);
                byEntityId.put(entityId, handle);
                byConnId.put(connId, handle);
                byConnection.put(connection, handle);
                joins.incrementAndGet();
                replayTracking(current);
            }
            catch (Throwable failure)
            {
                observerFailures.incrementAndGet();
            }
        }

        @Override
        public void onPlayerDisconnect(ServerPlayer player, Connection connection)
        {
            LmpServerSession current = session;
            if (current == null) return;
            try
            {
                if (!current.isOwnerThread()) return;
                PlayerHandle handle = connection == null ? null : byConnection.get(connection);
                if (handle == null && player != null) handle = byEntityId.get(player.getId());
                if (handle == null) return;
                dropTrackingFor(handle.entityId);
                removeHandle(handle);
                current.disconnect(handle.connId, LmpTime.monotonicMicros());
                disconnects.incrementAndGet();
            }
            catch (Throwable failure)
            {
                observerFailures.incrementAndGet();
            }
        }

        @Override
        public void onOwnerSnapshot(PacketSnapshot snapshot)
        {
            LmpServerSession current = session;
            if (current == null || snapshot == null) return;
            if (!current.isOwnerThread()) return;
            snapshots.incrementAndGet();
            try
            {
                int selfEntityId = (int) snapshot.playerIdentity().entityId();
                PlayerHandle handle = byEntityId.get(selfEntityId);
                if (handle == null) return;
                long now = LmpTime.monotonicMicros();

                if (snapshot instanceof PacketSnapshot.CustomPayload payload)
                {
                    if (payload.flow() == WireFlowCompat.SERVERBOUND)
                    {
                        handleInboundPayload(current, handle, payload, now);
                    }
                    return;
                }
                if (snapshot.flow() != WireFlowCompat.CLIENTBOUND) return;
                if (snapshot instanceof PacketSnapshot.AddEntity add)
                {
                    if (add.player() && add.entityId() != selfEntityId)
                    {
                        current.onAddEntity(selfEntityId, add.entityId(), now);
                    }
                }
                else if (snapshot instanceof PacketSnapshot.RemoveEntities remove)
                {
                    current.onRemoveEntities(selfEntityId, remove.entityIds().toIntArray(), now);
                }
                else if (snapshot instanceof PacketSnapshot.Respawn)
                {
                    current.onRespawn(selfEntityId, now);
                }
            }
            catch (Throwable failure)
            {
                observerFailures.incrementAndGet();
            }
        }

        @Override
        public void onServerTick(MinecraftServer server)
        {
            LmpServerSession current = session;
            if (current == null) return;
            if (!current.isOwnerThread()) return;
            try
            {
                int configured = ServerSettingsHolder.get().processingDelayMs;
                if (configured != appliedProcessingDelayMs)
                {
                    applyTiming(current, configured, true);
                    broadcastServerDelay();
                }
                current.tick(LmpTime.monotonicMicros());
            }
            catch (Throwable failure)
            {
                tickFailures.incrementAndGet();
                if (tickFailures.get() <= 4)
                {
                    LmpMc.LOGGER.warn("LMP server tick failed: {}", failure.toString());
                }
            }
        }
    }

    /** Called after a server config command changes a setting; applies timing immediately. */
    public static void onSettingChanged(String name)
    {
        if (!"processingDelayMs".equalsIgnoreCase(name)) return;
        LmpServerSession current = session;
        if (current == null || current.isClosed() || !current.isOwnerThread()) return;
        applyTiming(current, ServerSettingsHolder.get().processingDelayMs, true);
        broadcastServerDelay();
    }

    private static void applyTiming(LmpServerSession current, int processingDelayMs,
                                    boolean advertise)
    {
        try
        {
            current.applyTiming(processingDelayMs, advertise);
            appliedProcessingDelayMs = processingDelayMs;
        }
        catch (Throwable failure)
        {
            timingFailures.incrementAndGet();
            LmpMc.LOGGER.warn("LMP server timing update failed: {}", failure.toString());
        }
    }

    private static final class WireFlowCompat
    {
        static final com.mmujtabamain.lmpmc.capture.WireFlow SERVERBOUND =
                com.mmujtabamain.lmpmc.capture.WireFlow.SERVERBOUND;
        static final com.mmujtabamain.lmpmc.capture.WireFlow CLIENTBOUND =
                com.mmujtabamain.lmpmc.capture.WireFlow.CLIENTBOUND;
    }

    private static void handleInboundPayload(LmpServerSession current, PlayerHandle handle,
                                             PacketSnapshot.CustomPayload payload, long now)
    {
        if (payload.payloadTruncated()) return;
        String typeId = payload.payloadTypeId();
        byte[] body = payload.payloadBytes().copy();
        if (LmpPayload.ID.toString().equals(typeId))
        {
            if (body.length < 1 + LmpPayload.MIN_RECORD_BYTES
                || body.length > LmpPayload.MAX_BODY_BYTES)
            {
                inboundInvalid.incrementAndGet();
                return;
            }
            int channel = Byte.toUnsignedInt(body[0]);
            if (channel < LmpPayload.MIN_CHANNEL || channel > LmpPayload.MAX_CHANNEL)
            {
                inboundInvalid.incrementAndGet();
                return;
            }
            byte[] record = new byte[body.length - 1];
            System.arraycopy(body, 1, record, 0, record.length);
            inboundLmp.incrementAndGet();
            current.receiveLmp(handle.connId, channel, record, now);
            return;
        }
        if (LmpSeqPayload.ID.toString().equals(typeId))
        {
            SeqRecord seq = parseSeq(body);
            if (seq == null)
            {
                inboundInvalid.incrementAndGet();
                return;
            }
            inboundSeq.incrementAndGet();
            current.receiveSeq(handle.connId, seq.streamId(), seq.sequence());
        }
    }

    private record SeqRecord(int streamId, long sequence) { }

    /** Body layout: stream u8 | sequence varlong | element length varint | element bytes. */
    private static SeqRecord parseSeq(byte[] body)
    {
        if (body == null || body.length < 3 || body.length > LmpSeqPayload.MAX_BODY_BYTES)
            return null;
        int offset = 0;
        int stream = Byte.toUnsignedInt(body[offset++]);
        long sequence = 0;
        int shift = 0;
        int count = 0;
        while (true)
        {
            if (offset >= body.length || count >= 10) return null;
            int value = Byte.toUnsignedInt(body[offset++]);
            sequence |= (long) (value & 0x7F) << shift;
            count++;
            if ((value & 0x80) == 0) break;
            shift += 7;
        }
        if (sequence <= 0) return null;
        int length = 0;
        shift = 0;
        count = 0;
        while (true)
        {
            if (offset >= body.length || count >= 5) return null;
            int value = Byte.toUnsignedInt(body[offset++]);
            length |= (value & 0x7F) << shift;
            count++;
            if ((value & 0x80) == 0) break;
            shift += 7;
        }
        if (length < LmpSeqPayload.MIN_ELEMENT_BYTES || length > LmpSeqPayload.MAX_ELEMENT_BYTES)
            return null;
        if (body.length - offset != length) return null;
        return new SeqRecord(stream, sequence);
    }

    private static boolean sendOutbound(int connId, int channel, byte[] record)
    {
        PlayerHandle handle = byConnId.get(connId);
        if (handle == null) return false;
        try
        {
            if (!ServerPlayNetworking.canSend(handle.player, LmpPayload.TYPE)) return false;
            ServerPlayNetworking.send(handle.player, new LmpPayload(channel, record));
            return true;
        }
        catch (Throwable failure)
        {
            outboundSendFailures.incrementAndGet();
            return false;
        }
    }

    private static void removeHandle(PlayerHandle handle)
    {
        byEntityId.remove(handle.entityId);
        byConnId.remove(handle.connId);
        if (handle.connection != null) byConnection.remove(handle.connection);
    }

    private static void stopSession(String reason)
    {
        LmpServerSession current = session;
        session = null;
        byEntityId.clear();
        byConnId.clear();
        byConnection.clear();
        tracking.clear();
        if (current == null) return;
        try
        {
            current.close();
        }
        catch (Throwable failure)
        {
            observerFailures.incrementAndGet();
        }
        LmpMc.LOGGER.info(
                "LMP server preview stopped ({}): connects={} disconnects={} inbound={} seq={} "
                + "invalid={} interests={} introductions={} grants={} coverages={} outbound={} "
                + "outDropped={} tickFailures={}",
                reason, current.connects(), current.disconnects(), current.inboundRecords(),
                current.seqRecords(), current.invalidRecords(), current.interestsAdded(),
                current.introductionsCreated(), current.grantsIssued(), current.coveragesSent(),
                current.outboundRecords(), current.outboundDropped(), current.tickFailures()
        );
    }

    public static boolean isSessionActive()
    {
        LmpServerSession current = session;
        return current != null && !current.isClosed();
    }

    public static LmpServerSession currentSession()
    {
        return session;
    }

    public static long nativeUnavailableCount() { return nativeUnavailable.get(); }

    public static long joinCount() { return joins.get(); }

    public static long disconnectCount() { return disconnects.get(); }

    public static long snapshotCount() { return snapshots.get(); }

    public static long inboundLmpCount() { return inboundLmp.get(); }

    public static long inboundSeqCount() { return inboundSeq.get(); }

    public static long inboundInvalidCount() { return inboundInvalid.get(); }

    public static long outboundSendFailureCount() { return outboundSendFailures.get(); }

    public static long tickFailureCount() { return tickFailures.get(); }

    public static long observerFailureCount() { return observerFailures.get(); }

    public static long timingFailureCount() { return timingFailures.get(); }
}
