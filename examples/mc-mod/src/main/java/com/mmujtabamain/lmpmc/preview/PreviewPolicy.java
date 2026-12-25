package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.BlockPreviewStore.Entry;
import com.mmujtabamain.lmpmc.preview.PreviewElements.*;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.AuthoritativeMovement;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.StatusState;
import com.mmujtabamain.lmpmc.preview.RemotePreviewOverlay.*;

import com.mmujtabamain.lmpmc.capture.CaptureObservation.Action;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.preview.PacketReconciler.Prediction;
import com.mmujtabamain.lmpmc.preview.PreviewMetrics.Counter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** Minecraft adapters validate and describe field changes. PacketReconciler owns their lifetime. */
public final class PreviewPolicy
{
    public enum Outcome
    {
        APPLIED,
        DROPPED_INVALID,
        DROPPED_DUPLICATE,
        DROPPED_COVERED,
        DROPPED_WRONG_LEVEL,
        DROPPED_LOCAL_PLAYER,
        DROPPED_NO_TARGET,
        DROPPED_UNLOADED_CHUNK,
        DROPPED_INVALID_STATE,
        DROPPED_BLOCK_ENTITY,
        DROPPED_INVALID_STACK,
        DROPPED_BOUNDS,
        DROPPED_FAILURE
    }

    // Allow the full configured send, server processing and receive delays (2s each).
    public static final long DEFAULT_PREVIEW_TTL_MILLIS = 8_000L;
    private static final int MAX_LOGGED_FAILURES = 16;
    private static final System.Logger LOG =
            System.getLogger("com.mmujtabamain.lmpmc.preview");

    private final PreviewEnvironment environment;
    private final PreviewClock clock;
    private final long previewTtlMillis;
    private final RemotePreviewOverlay overlay = new RemotePreviewOverlay();
    private final BlockPreviewStore blocks = new BlockPreviewStore();
    private final PreviewMetrics metrics = new PreviewMetrics();

    private final PacketReconciler packets = new PacketReconciler(metrics, this::recordFailure);

    public PreviewPolicy(PreviewEnvironment environment)
    {
        this(environment, PreviewClock.SYSTEM, DEFAULT_PREVIEW_TTL_MILLIS);
    }

    public PreviewPolicy(PreviewEnvironment environment, PreviewClock clock, long previewTtlMillis)
    {
        this.environment = Objects.requireNonNull(environment, "environment");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (previewTtlMillis <= 0)
        {
            throw new IllegalArgumentException("previewTtlMillis must be positive");
        }
        this.previewTtlMillis = previewTtlMillis;
    }

    public RemotePreviewOverlay overlay()
    {
        return overlay;
    }

    public BlockPreviewStore blockStore()
    {
        return blocks;
    }

    public PreviewMetrics metrics()
    {
        return metrics;
    }

    /** Snapshot of all block positions currently tracked by the overlay. */
    public List<Long> previewedBlockPositions()
    {
        List<Long> positions = new ArrayList<>();
        for (Entry entry : blocks.entries())
        {
            positions.add(entry.blockPos);
        }
        return positions;
    }

    /** Currently cached confirmed movement state for an entity, or null if none is cached. */
    public MovementState confirmedMovementState(int entityId)
    {
        PlayerEntry entry = overlay.player(entityId);
        return entry == null || !entry.movement.hasConfirmed ? null : entry.movement.confirmed;
    }

    // ---------------------------------------------------------------------
    // Incoming previews
    // ---------------------------------------------------------------------

    public Outcome onPreview(int publisherId, int stream, long sequence, byte[] elementBytes)
    {
        if (publisherId < 0 || sequence <= 0 || elementBytes == null
            || !PreviewElements.isCoveredStream(stream))
        {
            metrics.increment(Counter.DROPPED_INVALID);
            return Outcome.DROPPED_INVALID;
        }
        Object decoded;
        try
        {
            decoded = switch (stream)
            {
                case PreviewElements.STREAM_MOVEMENT -> PreviewElements.decodeMovement(elementBytes);
                case PreviewElements.STREAM_BLOCK -> PreviewElements.decodeBlock(elementBytes);
                case PreviewElements.STREAM_STATUS ->
                {
                    Action action = Action.decode(elementBytes);
                    yield action == null ? PreviewElements.decodeStatus(elementBytes) : action;
                }
                default -> throw new IllegalArgumentException("unsupported stream " + stream);
            };
        }
        catch (Throwable failure)
        {
            metrics.increment(Counter.DROPPED_INVALID);
            return Outcome.DROPPED_INVALID;
        }

        StreamState streamState = overlay.getOrCreateStream(publisherId, stream);
        if (streamState == null)
        {
            metrics.increment(Counter.DROPPED_STREAM_BOUNDS);
            return Outcome.DROPPED_BOUNDS;
        }
        if (streamState.isCovered(sequence))
        {
            metrics.increment(Counter.DROPPED_COVERED);
            return Outcome.DROPPED_COVERED;
        }
        if (streamState.isDuplicateOrLate(sequence))
        {
            metrics.increment(Counter.DROPPED_DUPLICATE);
            return Outcome.DROPPED_DUPLICATE;
        }

        if (packets.full())
        {
            metrics.increment(Counter.DROPPED_QUEUE_BOUNDS);
            return Outcome.DROPPED_BOUNDS;
        }
        PacketId id = new PacketId(publisherId, stream, sequence);
        Outcome outcome = switch (stream)
        {
            case PreviewElements.STREAM_MOVEMENT -> applyMovementPreview(id, (MovementElement) decoded, elementBytes);
            case PreviewElements.STREAM_BLOCK -> applyBlockPreview(id, (BlockElement) decoded, elementBytes);
            case PreviewElements.STREAM_STATUS -> decoded instanceof Action action
                    ? applyAction(id, action, elementBytes)
                    : applyStatusPreview(id, (StatusElement) decoded, elementBytes);
            default -> Outcome.DROPPED_INVALID;
        };
        if (outcome == Outcome.APPLIED) streamState.recordSeen(sequence);
        return outcome;
    }

    private Outcome apply(Prediction prediction, Counter counter)
    {
        if (!packets.apply(prediction)) return Outcome.DROPPED_FAILURE;
        metrics.increment(Counter.APPLIED);
        metrics.increment(counter);
        return Outcome.APPLIED;
    }

    private Outcome applyMovementPreview(PacketId id, MovementElement element, byte[] bytes)
    {
        Target target = resolveTarget(id.publisher());
        if (target.outcome != null)
        {
            return target.outcome;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(target.entityId);
        if (entry == null)
        {
            metrics.increment(Counter.DROPPED_PLAYER_BOUNDS);
            return Outcome.DROPPED_BOUNDS;
        }
        Slot<MovementState> slot = entry.movement;
        Load load = ensureMovementConfirmed(entry, target.entityId);
        if (load == Load.FAILED)
        {
            return Outcome.DROPPED_FAILURE;
        }
        if (load == Load.MISSING)
        {
            metrics.increment(Counter.DROPPED_NO_TARGET);
            return Outcome.DROPPED_NO_TARGET;
        }
        Prediction packet = new Prediction(id, bytes, nowForPolicy(), entry);
        packet.add(slot, MovementState.from(element),
                value -> environment.applyMovementDirect(entry.entityId, value),
                value -> environment.restoreMovementDirect(entry.entityId, value), Counter.RESTORED_MOVEMENT);
        return apply(packet, Counter.APPLIED_MOVEMENT);
    }

    private Outcome applyBlockPreview(PacketId id, BlockElement element, byte[] bytes)
    {
        if (!publisherInCurrentLevel(id.publisher()))
        {
            metrics.increment(Counter.DROPPED_WRONG_LEVEL);
            return Outcome.DROPPED_WRONG_LEVEL;
        }
        try
        {
            if (!environment.isBlockLoaded(element.blockPos()))
            {
                metrics.increment(Counter.DROPPED_UNLOADED_CHUNK);
                return Outcome.DROPPED_UNLOADED_CHUNK;
            }
            if (!environment.isValidBlockStateId(element.stateId()))
            {
                metrics.increment(Counter.DROPPED_INVALID_STATE);
                return Outcome.DROPPED_INVALID_STATE;
            }
            if (environment.isBlockEntityState(element.stateId()))
            {
                metrics.increment(Counter.DROPPED_BLOCK_ENTITY);
                return Outcome.DROPPED_BLOCK_ENTITY;
            }
        }
        catch (Throwable failure)
        {
            recordFailure("validate block element", failure);
            return Outcome.DROPPED_FAILURE;
        }
        Entry entry = blocks.getOrCreate(element.blockPos());
        if (entry == null)
        {
            metrics.increment(Counter.DROPPED_BLOCK_BOUNDS);
            return Outcome.DROPPED_BOUNDS;
        }
        Load load = ensureBlockConfirmed(entry, element.blockPos());
        if (load == Load.FAILED)
        {
            blocks.removeIfCleared(element.blockPos());
            return Outcome.DROPPED_FAILURE;
        }
        if (load == Load.MISSING)
        {
            blocks.removeIfCleared(element.blockPos());
            metrics.increment(Counter.DROPPED_NO_TARGET);
            return Outcome.DROPPED_NO_TARGET;
        }
        if (load == Load.BLOCK_ENTITY)
        {
            blocks.removeIfCleared(element.blockPos());
            metrics.increment(Counter.DROPPED_BLOCK_ENTITY);
            return Outcome.DROPPED_BLOCK_ENTITY;
        }
        Prediction packet = new Prediction(id, bytes, nowForPolicy(), entry);
        packet.add(entry, element.stateId(),
                value -> environment.applyBlockDirect(entry.blockPos, value),
                value -> environment.restoreBlockDirect(entry.blockPos, value), Counter.RESTORED_BLOCK);
        Outcome outcome = apply(packet, Counter.APPLIED_BLOCK);
        blocks.removeIfCleared(entry.blockPos);
        return outcome;
    }

    private Outcome applyAction(PacketId id, Action action, byte[] bytes)
    {
        Target target = resolveTarget(id.publisher());
        if (target.outcome != null) return target.outcome;
        PlayerEntry entry = overlay.getOrCreatePlayer(target.entityId);
        if (entry == null) return Outcome.DROPPED_BOUNDS;
        Prediction packet = new Prediction(id, bytes, nowForPolicy(), entry);
        if (action.pose())
        {
            if (ensureMovementConfirmed(entry, entry.entityId) != Load.OK) return Outcome.DROPPED_NO_TARGET;
            entry.sneaking.confirmed = entry.movement.confirmed.toElement().sneaking();
            packet.add(entry.sneaking, action == Action.SNEAK,
                    value -> environment.applySneaking(entry.entityId, value),
                    value -> environment.applySneaking(entry.entityId, value), Counter.RESTORED_STATUS);
        }
        else
        {
            packet.add(entry.swing, action, value -> environment.swing(entry.entityId, value),
                    value -> environment.swing(entry.entityId, value), Counter.RESTORED_STATUS);
        }
        return apply(packet, Counter.APPLIED_STATUS);
    }

    public boolean hasPendingSwing(int entityId, java.util.function.Predicate<Action> matches)
    {
        PlayerEntry entry = overlay.player(entityId);
        return entry != null && packets.hasPending(entry.swing, value -> matches.test((Action) value));
    }

    private Outcome applyStatusPreview(PacketId id, StatusElement element, byte[] bytes)
    {
        try
        {
            if (element.mainHand() != null
                && !environment.isValidEncodedStack(element.mainHand().bytes()))
            {
                metrics.increment(Counter.DROPPED_INVALID_STACK);
                return Outcome.DROPPED_INVALID_STACK;
            }
            if (element.offHand() != null
                && !environment.isValidEncodedStack(element.offHand().bytes()))
            {
                metrics.increment(Counter.DROPPED_INVALID_STACK);
                return Outcome.DROPPED_INVALID_STACK;
            }
        }
        catch (Throwable failure)
        {
            recordFailure("validate status stack", failure);
            return Outcome.DROPPED_FAILURE;
        }
        Target target = resolveTarget(id.publisher());
        if (target.outcome != null)
        {
            return target.outcome;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(target.entityId);
        if (entry == null)
        {
            metrics.increment(Counter.DROPPED_PLAYER_BOUNDS);
            return Outcome.DROPPED_BOUNDS;
        }
        Load load = ensureStatusConfirmed(entry, target.entityId);
        if (load == Load.FAILED)
        {
            return Outcome.DROPPED_FAILURE;
        }
        if (load == Load.MISSING)
        {
            metrics.increment(Counter.DROPPED_NO_TARGET);
            return Outcome.DROPPED_NO_TARGET;
        }

        Prediction packet = new Prediction(id, bytes, nowForPolicy(), entry);
        packet.add(entry.livingFlags, element.livingFlags(),
                value -> environment.applyLivingFlagsDirect(entry.entityId, value),
                value -> environment.restoreLivingFlagsDirect(entry.entityId, value), Counter.RESTORED_STATUS);
        for (Hand hand : Hand.values())
        {
            EncodedStack stack = element.hand(hand);
            if (stack == null) continue;
            packet.add(entry.handSlot(hand), stack,
                    value -> environment.applyHandDirect(entry.entityId, hand, value.bytes()),
                    value -> environment.restoreHandDirect(entry.entityId, hand, value.bytes()), Counter.RESTORED_STATUS);
        }
        return apply(packet, Counter.APPLIED_STATUS);
    }

    /** Vanilla deltas update the rollback base. Only a sequence result can settle a preview. */
    public boolean onAuthoritativeMovement(int entityId, AuthoritativeMovement update)
    {
        if (entityId < 0 || update == null) return false;
        PlayerEntry entry = overlay.getOrCreatePlayer(entityId);
        if (entry == null) return false;
        Slot<MovementState> slot = entry.movement;
        Load load = ensureMovementConfirmed(entry, entityId);
        if (load == Load.FAILED)
        {
            return false;
        }
        MovementState base = load == Load.OK ? slot.confirmed : null;
        if (base == null && isCompleteMovement(update))
        {
            base = new MovementState(0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 0);
        }
        if (base == null) return false;
        try
        {
            slot.confirmed = update.applyTo(base);
            if (update.hasFlags()) entry.sneaking.confirmed = slot.confirmed.toElement().sneaking();
            slot.hasConfirmed = true;
        }
        catch (Throwable failure)
        {
            recordFailure("merge authoritative movement", failure);
            return false;
        }
        if (slot.active == null) return false;
        metrics.increment(Counter.STALE_AUTHORITATIVE_SKIPPED);
        return true;
    }

    /** Explicit teleports supersede any in-flight movement immediately. */
    public boolean onTeleport(int entityId, AuthoritativeMovement update)
    {
        if (!onAuthoritativeMovement(entityId, update)) return false;
        Slot<MovementState> slot = overlay.player(entityId).movement;
        slot.active = null;
        try
        {
            environment.applyMovementAuthoritativeDirect(entityId, slot.confirmed);
            metrics.increment(Counter.AUTHORITATIVE_REPLACEMENTS);
            metrics.increment(Counter.AUTHORITATIVE_MOVEMENT);
            return true;
        }
        catch (Throwable failure)
        {
            recordFailure("teleport", failure);
            return false;
        }
    }

    /**
     * Re-applies the active preview's movement pose/flags to the entity after vanilla applied a delayed
     * shared-flags/pose entity-data update. Position interpolation is left untouched.
     */
    public void reapplyActiveMovementPose(int entityId)
    {
        PlayerEntry entry = overlay.player(entityId);
        if (entry == null) return;
        try
        {
            if (entry.movement.active != null)
                environment.applyMovementPoseDirect(entityId, entry.movement.active.value());
            if (entry.sneaking.active != null)
                environment.applySneaking(entityId, entry.sneaking.active.value());
        }
        catch (Throwable failure)
        {
            recordFailure("reapply movement pose", failure);
        }
    }

    public boolean onAuthoritativeMovementFlags(int entityId, int flags)
    {
        try
        {
            return onAuthoritativeMovement(
                    entityId,
                    new AuthoritativeMovement(
                            false, 0.0, 0.0, 0.0, false, 0.0f, 0.0f, false,
                            0.0f, false, false, true, flags
                    )
            );
        }
        catch (Throwable failure)
        {
            metrics.increment(Counter.DROPPED_INVALID);
            return false;
        }
    }

    public boolean onAuthoritativeLivingFlags(int entityId, int livingFlags)
    {
        if (entityId < 0 || livingFlags < 0
            || (livingFlags & ~StatusElement.LIVING_FLAG_MASK) != 0)
        {
            metrics.increment(Counter.DROPPED_INVALID);
            return false;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(entityId);
        if (entry == null)
        {
            metrics.increment(Counter.DROPPED_PLAYER_BOUNDS);
            return false;
        }
        return observe(entry.livingFlags, livingFlags);
    }

    public boolean onAuthoritativeHand(int entityId, Hand hand, byte[] encodedStack)
    {
        if (entityId < 0 || hand == null || encodedStack == null)
        {
            metrics.increment(Counter.DROPPED_INVALID);
            return false;
        }
        EncodedStack stack;
        try
        {
            stack = EncodedStack.ofConfirmed(encodedStack);
        }
        catch (Throwable failure)
        {
            metrics.increment(Counter.DROPPED_INVALID);
            return false;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(entityId);
        if (entry == null)
        {
            metrics.increment(Counter.DROPPED_PLAYER_BOUNDS);
            return false;
        }
        return observe(entry.handSlot(hand), stack);
    }

    public boolean onAuthoritativeBlockUpdate(long blockPos, int newStateId)
    {
        Entry entry = blocks.entry(blockPos);
        return entry != null && newStateId >= 0 && observe(entry, newStateId);
    }

    // These vanilla handlers still perform their own writes. Record the latest state
    // independently of any receipt, without replaying the server packet ourselves.
    private static <T> boolean observe(Slot<T> slot, T value)
    {
        slot.confirmed = value;
        slot.hasConfirmed = true;
        return slot.active != null;
    }

    public int pendingPackets() { return packets.size(); }

    public void onVerdict(PacketId id, OwnedBytes accepted)
    {
        onCoverage(id.publisher(), id.stream(), id.sequence());
        packets.verdict(id, accepted);
        blocks.prune();
    }

    /** Coverage suppresses late previews. It says nothing about an individual action's validity. */
    public void onCoverage(int publisherId, int stream, long sequence)
    {
        if (publisherId < 0 || sequence < 0 || !PreviewElements.isCoveredStream(stream)) return;
        StreamState state = overlay.getOrCreateStream(publisherId, stream);
        if (state != null) state.recordCoverage(sequence);
    }

    public void tick() { expireStale(nowForPolicy()); }

    public void expireStale(long now)
    {
        packets.discard(packet -> now - packet.time() >= previewTtlMillis, Counter.RESTORED_BY_EXPIRY);
        blocks.prune();
    }

    public void onExpire(int publisherId, int stream, long upToSequence)
    {
        packets.discard(packet -> packet.id().publisher() == publisherId && packet.id().stream() == stream
                && packet.id().sequence() <= upToSequence, Counter.RESTORED_BY_EXPIRY);
        blocks.prune();
    }

    public void onDiscard(int publisherId, int stream)
    {
        onExpire(publisherId, stream, Long.MAX_VALUE);
    }

    public void onRouteLoss(int publisherId)
    {
        packets.discard(packet -> packet.id().publisher() == publisherId, Counter.RESTORED_BY_REVOKE);
        blocks.prune();
    }

    public void onRevoke(int publisherId)
    {
        onRouteLoss(publisherId);
    }

    public void onPeerLinkLoss(int publisherId)
    {
        onRouteLoss(publisherId);
    }

    public void onGrantTransfer(int publisherId)
    {
        onRouteLoss(publisherId);
    }

    public void onModeChange()
    {
        packets.discard(packet -> true, Counter.RESTORED_BY_RESET);
        overlay.clearPlayers();
        blocks.clear();
    }

    public void onServerPause() { onModeChange(); }
    public void onRespawn() { onSessionReset(); }
    public void onDimensionChange() { onSessionReset(); }
    public void onLevelUnload() { onSessionReset(); }
    public void onDisconnect() { onSessionReset(); }

    public void onSessionReset()
    {
        onModeChange();
        overlay.clear();
    }

    public void onEntityRemoved(int entityId)
    {
        PlayerEntry entry = overlay.player(entityId);
        if (entry == null) return;
        packets.discard(packet -> packet.target() == entry, Counter.RESTORED_BY_RESET);
        overlay.removePlayer(entityId);
    }

    public void onBlockUnload(long blockPos)
    {
        Entry entry = blocks.entry(blockPos);
        if (entry == null) return;
        packets.discard(packet -> packet.target() == entry, Counter.RESTORED_BY_RESET);
        blocks.remove(blockPos);
    }

    public void onBlocksUnloaded(Collection<Long> positions)
    {
        if (positions != null) positions.forEach(this::onBlockUnload);
    }

    private Target resolveTarget(int publisherId)
    {
        try
        {
            if (!environment.isPublisherInCurrentLevel(publisherId))
            {
                metrics.increment(Counter.DROPPED_WRONG_LEVEL);
                return new Target(-1, Outcome.DROPPED_WRONG_LEVEL);
            }
            int entityId = environment.resolveRemotePlayerEntity(publisherId);
            if (entityId < 0)
            {
                metrics.increment(Counter.DROPPED_NO_TARGET);
                return new Target(-1, Outcome.DROPPED_NO_TARGET);
            }
            if (entityId == environment.localPlayerEntityId())
            {
                metrics.increment(Counter.DROPPED_LOCAL_PLAYER);
                return new Target(-1, Outcome.DROPPED_LOCAL_PLAYER);
            }
            return new Target(entityId, null);
        }
        catch (Throwable failure)
        {
            recordFailure("resolve publisher target", failure);
            return new Target(-1, Outcome.DROPPED_FAILURE);
        }
    }

    private boolean publisherInCurrentLevel(int publisherId)
    {
        try
        {
            return environment.isPublisherInCurrentLevel(publisherId);
        }
        catch (Throwable failure)
        {
            recordFailure("query publisher level", failure);
            return false;
        }
    }

    private Load ensureMovementConfirmed(PlayerEntry entry, int entityId)
    {
        Slot<MovementState> slot = entry.movement;
        if (slot.hasConfirmed)
        {
            return Load.OK;
        }
        try
        {
            MovementState state = environment.confirmedMovement(entityId);
            if (state == null)
            {
                return Load.MISSING;
            }
            slot.confirmed = state;
            slot.hasConfirmed = true;
            return Load.OK;
        }
        catch (Throwable failure)
        {
            recordFailure("read confirmed movement", failure);
            return Load.FAILED;
        }
    }

    private Load ensureBlockConfirmed(Entry entry, long blockPos)
    {
        if (entry.hasConfirmed)
        {
            return Load.OK;
        }
        try
        {
            int confirmed = environment.confirmedBlockState(blockPos);
            if (confirmed < 0 || !environment.isValidBlockStateId(confirmed))
            {
                return Load.MISSING;
            }
            if (environment.isBlockEntityState(confirmed))
            {
                return Load.BLOCK_ENTITY;
            }
            entry.confirmed = confirmed;
            entry.hasConfirmed = true;
            return Load.OK;
        }
        catch (Throwable failure)
        {
            recordFailure("read confirmed block", failure);
            return Load.FAILED;
        }
    }

    private Load ensureStatusConfirmed(PlayerEntry entry, int entityId)
    {
        Slot<Integer> living = entry.livingFlags;
        Slot<EncodedStack> main = entry.mainHand;
        Slot<EncodedStack> off = entry.offHand;
        if (living.hasConfirmed && main.hasConfirmed && off.hasConfirmed)
        {
            return Load.OK;
        }
        try
        {
            StatusState state = environment.confirmedStatus(entityId);
            if (state == null)
            {
                return Load.MISSING;
            }
            if (!living.hasConfirmed)
            {
                living.confirmed = state.livingFlags();
                living.hasConfirmed = true;
            }
            if (!main.hasConfirmed)
            {
                if (state.mainHand() == null)
                {
                    return Load.MISSING;
                }
                main.confirmed = state.mainHand();
                main.hasConfirmed = true;
            }
            if (!off.hasConfirmed)
            {
                if (state.offHand() == null)
                {
                    return Load.MISSING;
                }
                off.confirmed = state.offHand();
                off.hasConfirmed = true;
            }
            return Load.OK;
        }
        catch (Throwable failure)
        {
            recordFailure("read confirmed status", failure);
            return Load.FAILED;
        }
    }

    private boolean isCompleteMovement(AuthoritativeMovement update)
    {
        return update.hasPosition() && update.hasRotation() && update.hasHeadYaw()
               && (update.hasFlags() || update.hasOnGround());
    }

    private long nowForPolicy()
    {
        try
        {
            return clock.nowMillis();
        }
        catch (Throwable failure)
        {
            recordFailure("clock", failure);
            return 0L;
        }
    }

    private void recordFailure(String context, Throwable failure)
    {
        metrics.increment(Counter.FAILURES);
        if (metrics.get(Counter.FAILURES) <= MAX_LOGGED_FAILURES)
        {
            String message = failure.getClass().getSimpleName()
                             + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
            if (message.length() > 200)
            {
                message = message.substring(0, 200);
            }
            LOG.log(System.Logger.Level.WARNING, "preview " + context + " failed: " + message);
        }
    }

    private enum Load
    {
        OK,
        MISSING,
        FAILED,
        BLOCK_ENTITY
    }

    private record Target(int entityId, Outcome outcome)
    {
    }
}
