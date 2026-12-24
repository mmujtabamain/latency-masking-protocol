package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.capture.CaptureMask;
import com.mmujtabamain.lmpmc.capture.CaptureMiddleware;
import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.capture.DuplicateGate;
import com.mmujtabamain.lmpmc.capture.ObservationIntake;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.capture.OwnerThreadCapturePump;
import com.mmujtabamain.lmpmc.capture.OwnerThreadIntake;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.PreHandleGate;
import com.mmujtabamain.lmpmc.capture.SnapshotPolicyGates;
import com.mmujtabamain.lmpmc.capture.mc.ClientMovementObserver;
import com.mmujtabamain.lmpmc.capture.mc.ClientPredictionObserver;
import com.mmujtabamain.lmpmc.capture.mc.ClientStatusObserver;
import com.mmujtabamain.lmpmc.capture.mc.ConnectionCaptureHooks;
import com.mmujtabamain.lmpmc.capture.mc.ItemStackSnapshots;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.world.InteractionHand;

/**
 * Client wiring for the read-only capture seam.
 *
 * <p>The client play connection attaches a both-direction tap so the owner-thread pump sees
 * inbound authoritative packets and inbound/outbound LMP payloads as well as outbound triggers.
 * Local observers sample the vanilla local player and the first outermost predicted block change
 * on the client thread only; they never mutate level, entity or prediction-handler state.</p>
 */
public final class ClientCapture
{
    public static final int CONNECTION_QUEUE_CAPACITY = 256;
    public static final int OWNER_INTAKE_CAPACITY = 4096;
    public static final int DRAIN_BUDGET_PER_TICK = 256;
    public static final int OBSERVATION_INTAKE_CAPACITY = 1024;

    private static CaptureMiddleware middleware;
    private static OwnerThreadIntake intake;
    private static OwnerThreadCapturePump pump;
    private static ObservationIntake observationIntake;
    private static ClientMovementObserver movementObserver;
    private static ClientStatusObserver statusObserver;
    private static ClientPredictionObserver predictionObserver;
    private static ClientLevel observedLevel;
    private static boolean movementBaselinePending;
    private static volatile ClientCaptureSink sink;
    private static long sinkFailures;

    private ClientCapture() { }

    public static synchronized void init()
    {
        if (middleware != null) return;

        OwnerThreadIntake ownerIntake = new OwnerThreadIntake(OWNER_INTAKE_CAPACITY, Thread.currentThread());
        // Policy gates belong to the owner-thread pump, never to the packet tap.
        SnapshotPolicyGates gates = new SnapshotPolicyGates();
        OwnerThreadCapturePump ownerPump = new OwnerThreadCapturePump(ownerIntake,
            gates, gates, ClientCapture::acceptOwnerSnapshot);
        CaptureMiddleware capture = new CaptureMiddleware(ownerIntake::offer,
            CONNECTION_QUEUE_CAPACITY, "lmp-capture-worker", true);

        ObservationIntake observations =
            new ObservationIntake(OBSERVATION_INTAKE_CAPACITY, Thread.currentThread());
        ClientMovementObserver movement =
            new ClientMovementObserver(observations::offer, Thread.currentThread());
        ClientStatusObserver status =
            new ClientStatusObserver(observations::offer, Thread.currentThread());
        ClientPredictionObserver prediction =
            new ClientPredictionObserver(observations::offer, Thread.currentThread());

        intake = ownerIntake;
        pump = ownerPump;
        observationIntake = observations;
        movementObserver = movement;
        statusObserver = status;
        predictionObserver = prediction;
        observedLevel = null;
        movementBaselinePending = false;
        middleware = capture;
        ConnectionCaptureHooks.install(capture);

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
            ConnectionCaptureHooks.attach(handler.getConnection(), CaptureMask.BOTH));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ConnectionCaptureHooks.detach(handler.getConnection());
            resetClientObservers(true);
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            try
            {
                ownerPump.drain(DRAIN_BUDGET_PER_TICK);
                tickObservers(client);
                observations.drain(DRAIN_BUDGET_PER_TICK, ClientCapture::acceptOwnerObservation);
                ClientCaptureSink currentSink = sink;
                if (currentSink != null)
                {
                    try
                    {
                        currentSink.onTickEnd(client);
                    }
                    catch (Throwable ignored)
                    {
                        sinkFailures++;
                    }
                }
            }
            catch (Throwable ignored)
            {
                // Capture must never break the client tick loop.
            }
        });
    }

    public static void attach(Connection connection)
    {
        ConnectionCaptureHooks.attach(connection, CaptureMask.BOTH);
    }

    public static void detach(Connection connection)
    {
        ConnectionCaptureHooks.detach(connection);
    }

    public static void setSink(ClientCaptureSink newSink)
    {
        sink = newSink;
    }

    public static long sinkFailureCount()
    {
        return sinkFailures;
    }

    public static boolean isCaptureEnabled()
    {
        return ConnectionCaptureHooks.isEnabled();
    }

    public static void setCaptureEnabled(boolean enabled)
    {
        ConnectionCaptureHooks.setEnabled(enabled);
    }

    /** Called by the read-only prediction mixin after an outermost ClientLevel.setBlock returns. */
    public static void onPredictedBlock(ClientLevel level, int sequence, long blockPos,
        int blockStateId, boolean hasBlockEntity)
    {
        try
        {
            ClientPredictionObserver observer = predictionObserver;
            if (observer == null) return;
            synchronizeLevel(level);
            observer.observeOutermostPredictedBlock(sequence, blockPos, blockStateId, hasBlockEntity);
        }
        catch (Throwable ignored)
        {
            // Observation must never disturb vanilla block updates.
        }
    }

    /** Called by the read-only prediction mixin when an authoritative block-change ack arrives. */
    public static void onBlockChangedAck(int sequence)
    {
        try
        {
            ClientPredictionObserver observer = predictionObserver;
            if (observer != null) observer.acknowledge(sequence);
        }
        catch (Throwable ignored)
        {
            // Observation must never disturb vanilla acknowledgement handling.
        }
    }

    private static void tickObservers(Minecraft client)
    {
        ClientPredictionObserver prediction = predictionObserver;
        ClientLevel level = client.level;
        if (level != observedLevel) synchronizeLevel(level);
        if (prediction != null) prediction.tick();

        LocalPlayer player = client.player;
        if (player == null || level == null) return;

        ClientMovementObserver movement = movementObserver;
        if (movement != null)
        {
            if (movementBaselinePending)
            {
                movement.syncBaseline(player.getX(), player.getY(), player.getZ(),
                    player.getYRot(), player.getXRot(), player.getYHeadRot(), player.onGround(),
                    player.isCrouching(), player.isSprinting(), player.isSwimming(),
                    player.isFallFlying());
                movementBaselinePending = false;
            }
            else
            {
                movement.observe(player.getX(), player.getY(), player.getZ(), player.getYRot(),
                    player.getXRot(), player.getYHeadRot(), player.onGround(),
                    player.isCrouching(), player.isSprinting(), player.isSwimming(),
                    player.isFallFlying());
            }
        }

        ClientStatusObserver status = statusObserver;
        if (status != null)
        {
            boolean using = player.isUsingItem();
            boolean offhandUsing = using && player.getUsedItemHand() == InteractionHand.OFF_HAND;
            int livingFlags = (using ? CaptureObservation.LIVING_FLAG_USING_ITEM : 0)
                | (offhandUsing ? CaptureObservation.LIVING_FLAG_OFFHAND_USING : 0);
            OwnedBytes mainHand = ItemStackSnapshots.encodeForHandOrOmit(player.getMainHandItem());
            OwnedBytes offHand = ItemStackSnapshots.encodeForHandOrOmit(player.getOffhandItem());
            status.observe(livingFlags, mainHand, offHand);
        }
    }

    private static void synchronizeLevel(ClientLevel level)
    {
        if (level == observedLevel) return;
        observedLevel = level;
        resetClientObservers(true);
    }

    private static void resetClientObservers(boolean suppressMovementBaseline)
    {
        movementBaselinePending = suppressMovementBaseline;
        try
        {
            if (movementObserver != null) movementObserver.reset();
        }
        catch (Throwable ignored)
        {
            // Observation reset must never disturb join/disconnect/tick handling.
        }
        try
        {
            if (statusObserver != null) statusObserver.reset();
        }
        catch (Throwable ignored)
        {
            // Observation reset must never disturb join/disconnect/tick handling.
        }
        try
        {
            if (predictionObserver != null) predictionObserver.reset();
        }
        catch (Throwable ignored)
        {
            // Observation reset must never disturb join/disconnect/tick handling.
        }
        try
        {
            if (observationIntake != null) observationIntake.clear();
        }
        catch (Throwable ignored)
        {
            // Observation reset must never disturb join/disconnect/tick handling.
        }
    }

    /**
     * Owner-thread packet sink placeholder. Local correction/respawn snapshots reset local
     * observer baselines so a subsequent sample is authored only after new local movement.
     */
    private static void acceptOwnerSnapshot(PacketSnapshot snapshot)
    {
        if (snapshot instanceof PacketSnapshot.PlayerPosition
            || snapshot instanceof PacketSnapshot.PlayerRotation
            || snapshot instanceof PacketSnapshot.AcceptTeleportation)
        {
            movementBaselinePending = true;
        }
        else if (snapshot instanceof PacketSnapshot.Respawn)
        {
            resetClientObservers(true);
        }
        ClientCaptureSink currentSink = sink;
        if (currentSink != null)
        {
            try
            {
                currentSink.onSnapshot(snapshot);
            }
            catch (Throwable ignored)
            {
                sinkFailures++;
            }
        }
    }

    /** Owner-thread observation sink extension point for the LMP client session. */
    private static void acceptOwnerObservation(CaptureObservation observation)
    {
        ClientCaptureSink currentSink = sink;
        if (currentSink == null) return;
        try
        {
            currentSink.onObservation(observation);
        }
        catch (Throwable ignored)
        {
            sinkFailures++;
        }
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

    static ObservationIntake observationIntake()
    {
        return observationIntake;
    }

    static ClientMovementObserver movementObserver()
    {
        return movementObserver;
    }

    static ClientStatusObserver statusObserver()
    {
        return statusObserver;
    }

    static ClientPredictionObserver predictionObserver()
    {
        return predictionObserver;
    }

    public static int pendingObservationCount()
    {
        ObservationIntake current = observationIntake;
        return current == null ? 0 : current.pendingCount();
    }

    public static long offeredObservationCount()
    {
        ObservationIntake current = observationIntake;
        return current == null ? 0 : current.offeredCount();
    }

    public static long droppedObservationCount()
    {
        ObservationIntake current = observationIntake;
        return current == null ? 0 : current.droppedCount();
    }

    public static long processedObservationCount()
    {
        ObservationIntake current = observationIntake;
        return current == null ? 0 : current.processedCount();
    }
}
