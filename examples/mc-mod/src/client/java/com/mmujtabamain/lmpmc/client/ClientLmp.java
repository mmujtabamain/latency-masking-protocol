package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.LmpMc;
import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.lmp.*;
import com.mmujtabamain.lmpmc.mixin.ConnectionAccessor;
import com.mmujtabamain.lmpmc.natives.LmpConfig;
import com.mmujtabamain.lmpmc.natives.NativeLmp;
import com.mmujtabamain.lmpmc.natives.NativeLoader;
import com.mmujtabamain.lmpmc.net.DelayHandler;
import com.mmujtabamain.lmpmc.peer.PeerLinkManagerTransport;
import com.mmujtabamain.lmpmc.preview.PreviewClock;
import com.mmujtabamain.lmpmc.preview.PreviewMetrics.Counter;
import io.netty.channel.Channel;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Client play-session lifecycle and transport wiring for the reduced LMP preview surface.
 *
 * <p>Everything here runs on the client owner thread. The capture seam remains read-only: this
 * class only consumes its owner-thread snapshot/observation callbacks and registers the typed upstream payload
 * receivers.</p>
 */
public final class ClientLmp
{
    private static final int MAX_PENDING_INBOUND = 256;
    private static final int MAX_CONSECUTIVE_TICK_FAILURES = 20;

    private static boolean registered;
    private static volatile LmpClientSession session;
    private static volatile boolean appliedLmp = true;
    private static volatile ClientCaptureSink installedSink;
    private static final ConcurrentLinkedQueue<PendingRecord> pendingInbound =
            new ConcurrentLinkedQueue<>();
    private static final AtomicInteger pendingInboundCount = new AtomicInteger();
    private static final AtomicLong joins = new AtomicLong();
    private static final AtomicLong disconnects = new AtomicLong();
    private static final AtomicLong nativeUnavailable = new AtomicLong();
    private static final AtomicLong inboundPayloads = new AtomicLong();
    private static final AtomicLong inboundSeqIgnored = new AtomicLong();
    private static final AtomicLong inboundDropped = new AtomicLong();
    private static final AtomicLong tickFailures = new AtomicLong();
    private static final AtomicLong consecutiveTickFailures = new AtomicLong();
    private static final AtomicLong snapshotCalls = new AtomicLong();
    private static final AtomicLong worldResets = new AtomicLong();
    private static final AtomicLong upstreamSendFailures = new AtomicLong();
    private static final AtomicLong seqSendFailures = new AtomicLong();
    private static final AtomicLong sessionStartFailures = new AtomicLong();
    private static final AtomicLong lastTickMicros = new AtomicLong();

    private ClientLmp() { }

    public static synchronized void register()
    {
        if (registered) return;
        registered = true;

        ClientCaptureSink captureSink = new ClientCaptureSink()
        {
            @Override
            public void onSnapshot(PacketSnapshot snapshot)
            {
                snapshotCalls.incrementAndGet();
            }

            @Override
            public void onObservation(CaptureObservation observation)
            {
                LmpClientSession current = session;
                if (current == null || !current.isActive()) return;
                try
                {
                    current.onObservation(observation, LmpTime.monotonicMicros());
                }
                catch (Throwable ignored)
                {
                    // Preview publishing must never disturb capture or gameplay.
                }
            }

            @Override
            public void onTickEnd(Minecraft client)
            {
                tickClient();
            }
        };
        installedSink = captureSink;
        ClientCapture.setSink(captureSink);

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                                                 {
                                                     installDelay(handler.getConnection());
                                                     startSession(client);
                                                 });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
        {
            LmpClientSession departing = session;
            client.execute(() ->
            {
                if (session == departing) stopSession("disconnect");
            });
        });

        ClientPlayNetworking.registerGlobalReceiver(
                LmpPayload.TYPE, (payload, context) ->
                        context.client().execute(() -> onInboundPayload(payload))
        );
        ClientPlayNetworking.registerGlobalReceiver(
                LmpSeqPayload.TYPE, (payload, context) ->
                        context.client().execute(() ->
                                                 {
                                                     inboundSeqIgnored.incrementAndGet();
                                                 })
        );
        ClientPlayNetworking.registerGlobalReceiver(
                PacketVerdict.TYPE, (result, context) ->
                {
                    LmpClientSession current = session;
                    context.client().execute(() ->
                    {
                        if (current != null && session == current && current.policy() != null)
                            current.policy().onVerdict(result.id(), result.digest());
                    });
                }
        );
        ClientPlayNetworking.registerGlobalReceiver(
                ServerDelayPayload.TYPE, (payload, context) ->
                        context.client().execute(() ->
                                                         ClientHud.setServerProcessingDelay(payload.processingDelayMs()))
        );

        ClientTickEvents.END_CLIENT_TICK.register(client ->
                                                  {
                                                      // ClientCapture's own END_CLIENT_TICK listener already invokes onTickEnd; this guard
                                                      // only services the session if the capture listener was disabled somewhere.
                                                      if (ClientCapture.isCaptureEnabled()) return;
                                                      tickClient();
                                                  });
    }

    private static void startSession(Minecraft client)
    {
        try
        {
            stopSession("rejoin");
            joins.incrementAndGet();
            if (!NativeLoader.isAvailable())
            {
                nativeUnavailable.incrementAndGet();
                LmpMc.LOGGER.warn("LMP preview disabled: {}", NativeLoader.failureReason());
                return;
            }
            MinecraftPreviewEnvironment environment = new MinecraftPreviewEnvironment(client);
            PreviewClock clock = () -> LmpTime.monotonicMicros() / 1_000L;
            LmpClientSession.UpstreamSender upstream = new LmpClientSession.UpstreamSender()
            {
                @Override
                public boolean sendUpstream(int channel, byte[] record)
                {
                    try
                    {
                        if (!ClientPlayNetworking.canSend(LmpPayload.TYPE)) return false;
                        ClientPlayNetworking.send(new LmpPayload(channel, record));
                        return true;
                    }
                    catch (Throwable failure)
                    {
                        upstreamSendFailures.incrementAndGet();
                        return false;
                    }
                }

                @Override
                public boolean sendSeq(int stream, long sequence, byte[] element)
                {
                    try
                    {
                        if (!ClientPlayNetworking.canSend(LmpSeqPayload.TYPE)) return false;
                        ClientPlayNetworking.send(new LmpSeqPayload(stream, sequence, element));
                        return true;
                    }
                    catch (Throwable failure)
                    {
                        seqSendFailures.incrementAndGet();
                        return false;
                    }
                }
            };
            LmpClientSession created = new LmpClientSession(
                    LmpConfig.defaults(),
                    NativeLmp.MODE_PEERS, environment, clock, upstream,
                    () -> PeerLinkManagerTransport.create(
                            () -> ClientSettingsHolder.get().peerReceivingDelayMs,
                            () -> ClientSettingsHolder.get().peerSendingDelayMs
                    )
            );
            session = created;
            long now = LmpTime.monotonicMicros();
            boolean startEnabled = ClientSettingsHolder.get().lmp;
            if (!created.start(0, now, startEnabled))
            {
                session = null;
                sessionStartFailures.incrementAndGet();
                LmpMc.LOGGER.warn("LMP preview disabled: peer listener or native client could not start");
                created.close();
                return;
            }
            appliedLmp = startEnabled;
            LmpMc.LOGGER.info(
                    "LMP preview session started (LMP {}, peer port {})",
                    startEnabled ? "on" : "off", created.peerPort()
            );
        }
        catch (Throwable failure)
        {
            sessionStartFailures.incrementAndGet();
            LmpMc.LOGGER.warn("LMP preview session failed to start: {}", failure.toString());
            stopSession("start-failure");
        }
    }

    private static void stopSession(String reason)
    {
        LmpClientSession current = session;
        session = null;
        appliedLmp = true;
        lastServerRttMicros = -1;
        pendingInbound.clear();
        pendingInboundCount.set(0);
        consecutiveTickFailures.set(0);
        if (current != null)
        {
            try
            {
                if (current.policy() != null)
                {
                    var metrics = current.policy().metrics();
                    LmpMc.LOGGER.info("LMP verdicts accepted={} rejected={} pending={}",
                            metrics.get(Counter.AUTHORITATIVE_CONFIRMED), metrics.get(Counter.REJECTED),
                            current.policy().pendingPackets());
                }
                current.close();
            }
            catch (Throwable failure)
            {
                LmpMc.LOGGER.warn("LMP preview session close failed: {}", failure.toString());
            }
            disconnects.incrementAndGet();
            LmpMc.LOGGER.info(
                    "LMP preview session stopped ({}): published={} dropped={} inbound={} invalid={} "
                    + "peerEvents={} outbound={} outDropped={} dials={} dialFailures={} hangups={} "
                    + "coreEvents={} policyFailures={}",
                    reason, current.observationsPublished(), current.observationsDropped(),
                    current.upstreamRecords(), current.upstreamInvalid(), current.peerEvents(),
                    current.outboundRecords(), current.outboundDropped(), current.dials(),
                    current.dialFailures(), current.hangups(), current.coreEvents(),
                    current.policyFailures()
            );
        }
    }

    private static void onInboundPayload(LmpPayload payload)
    {
        inboundPayloads.incrementAndGet();
        LmpClientSession current = session;
        if (current == null || !current.isActive()) return;
        byte[] record = payload.recordBytes();
        int channel = payload.channel();
        if (current.isOwnerThread())
        {
            safeReceive(current, channel, record);
            return;
        }
        if (pendingInboundCount.get() >= MAX_PENDING_INBOUND)
        {
            inboundDropped.incrementAndGet();
            return;
        }
        pendingInbound.add(new PendingRecord(channel, record));
        pendingInboundCount.incrementAndGet();
    }

    /** Drains non-owner-thread inbound handoffs on the client/packet thread in arrival order. */
    public static void drainPendingInbound()
    {
        LmpClientSession current = session;
        if (current == null || !current.isActive() || !current.isOwnerThread()) return;
        PendingRecord record;
        while ((record = pendingInbound.poll()) != null)
        {
            pendingInboundCount.decrementAndGet();
            safeReceive(current, record.channel(), record.record());
        }
    }

    private static void safeReceive(LmpClientSession current, int channel, byte[] record)
    {
        try
        {
            current.onUpstreamRecord(channel, record, LmpTime.monotonicMicros());
        }
        catch (Throwable failure)
        {
            tickFailures.incrementAndGet();
        }
    }

    private static void tickClient()
    {
        LmpClientSession current = session;
        if (current == null || !current.isActive()) return;
        if (!current.isOwnerThread()) return;
        try
        {
            long now = LmpTime.monotonicMicros();
            lastTickMicros.set(now);
            applySettings(current, now);
            updateServerRtt(current, now);
            drainPendingInbound();
            current.tick(now);
            consecutiveTickFailures.set(0);
        }
        catch (Throwable failure)
        {
            tickFailures.incrementAndGet();
            long streak = consecutiveTickFailures.incrementAndGet();
            if (streak == 1 || streak == MAX_CONSECUTIVE_TICK_FAILURES)
            {
                LmpMc.LOGGER.warn(
                        "LMP preview tick failure (streak {}): {}", streak,
                        failure.toString()
                );
            }
            if (streak >= MAX_CONSECUTIVE_TICK_FAILURES)
            {
                stopSession("tick-failure");
            }
        }
    }

    /** Applies a settings change immediately when called on the client owner thread. */
    public static void onSettingsChanged()
    {
        try
        {
            LmpClientSession current = session;
            if (current == null || !current.isActive() || !current.isOwnerThread()) return;
            applySettings(current, LmpTime.monotonicMicros());
        }
        catch (Throwable failure)
        {
            tickFailures.incrementAndGet();
        }
    }

    private static long lastServerRttMicros = -1;

    private static void updateServerRtt(LmpClientSession current, long now)
    {
        if (!current.isEnabled()) return;
        try
        {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null || minecraft.player == null
                || minecraft.getConnection() == null) return;
            net.minecraft.client.multiplayer.PlayerInfo info =
                    minecraft.getConnection().getPlayerInfo(minecraft.player.getUUID());
            if (info == null) return;
            int latencyMs = info.getLatency();
            if (latencyMs < 0) return;
            long micros = latencyMs * 1000L;
            if (micros == lastServerRttMicros) return;
            lastServerRttMicros = micros;
            current.setServerRtt(micros, now);
        }
        catch (Throwable ignored)
        {
            // RTT reporting is best-effort diagnostics for adaptive route admission.
        }
    }

    private static void applySettings(LmpClientSession current, long now)
    {
        boolean want = ClientSettingsHolder.get().lmp;
        if (want == appliedLmp) return;
        boolean ok = current.setEnabled(want, now);
        if (ok)
        {
            appliedLmp = want;
            LmpMc.LOGGER.info("LMP preview switched {} live", want ? "on" : "off");
        }
        else
        {
            appliedLmp = want;
            LmpMc.LOGGER.warn(
                    "LMP preview failed to switch {} (staying fail-closed)",
                    want ? "on" : "off"
            );
        }
    }

    /** Installs the live simulated connection delay once at the head of the play connection. */
    private static void installDelay(Connection connection)
    {
        try
        {
            if (connection == null || connection.isMemoryConnection()) return;
            Channel channel = ((ConnectionAccessor) connection).lmp$channel();
            if (channel == null) return;
            if (channel.pipeline().get(DelayHandler.NAME) != null) return;
            channel.pipeline().addFirst(
                    DelayHandler.NAME, new DelayHandler(
                            new DelayHandler.Direction(() -> ClientSettingsHolder.get().receivingDelayMs),
                            new DelayHandler.Direction(() -> ClientSettingsHolder.get().sendingDelayMs)
                    )
            );
        }
        catch (Throwable failure)
        {
            LmpMc.LOGGER.warn(
                    "LMP MC: could not install simulated connection delay: {}",
                    failure.toString()
            );
        }
    }

    /** Called by the authoritative lifecycle mixin before a respawn/dimension swap clears state. */
    public static void onWorldChange()
    {
        LmpClientSession current = session;
        if (current == null || !current.isActive() || !current.isOwnerThread()) return;
        worldResets.incrementAndGet();
        try
        {
            if (!current.resetPeerLinksForWorldChange(LmpTime.monotonicMicros()))
            {
                stopSession("world-change-reset-failed");
            }
        }
        catch (Throwable failure)
        {
            stopSession("world-change-failure");
        }
    }

    public static boolean isSessionActive()
    {
        LmpClientSession current = session;
        return current != null && current.isActive();
    }

    public static LmpClientSession currentSession()
    {
        return session;
    }

    public static long joinCount() { return joins.get(); }

    public static long disconnectCount() { return disconnects.get(); }

    public static long nativeUnavailableCount() { return nativeUnavailable.get(); }

    public static long inboundPayloadCount() { return inboundPayloads.get(); }

    public static long inboundSeqIgnoredCount() { return inboundSeqIgnored.get(); }

    public static long inboundDroppedCount() { return inboundDropped.get(); }

    public static long tickFailureCount() { return tickFailures.get(); }

    public static long snapshotCallCount() { return snapshotCalls.get(); }

    public static long worldResetCount() { return worldResets.get(); }

    public static long upstreamSendFailureCount() { return upstreamSendFailures.get(); }

    public static long seqSendFailureCount() { return seqSendFailures.get(); }

    public static long sessionStartFailureCount() { return sessionStartFailures.get(); }

    public static int pendingInboundCount() { return pendingInboundCount.get(); }

    public static long lastTickMicros() { return lastTickMicros.get(); }

    private record PendingRecord(int channel, byte[] record)
    {
        PendingRecord
        {
            record = record.clone();
        }
    }
}
