package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.BlockPreviewStore.Entry;
import com.mmujtabamain.lmpmc.preview.PreviewElements.*;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.AuthoritativeMovement;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.StatusState;
import com.mmujtabamain.lmpmc.preview.RemotePreviewOverlay.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Pure owner-thread preview policy state machine: validation, bounded overlays, direct application, authoritative
 * replacement barriers, coverage/expiry/revocation restoration and failure isolation.
 *
 * <p>No Minecraft types are referenced here. All world/entity effects go through
 * {@link PreviewEnvironment}; later Minecraft codecs/mixins supply small adapters.
 */
public final class PreviewPolicy
{
    public enum Outcome
    {
        APPLIED,
        QUEUED,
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
        DROPPED_BARRIER,
        DROPPED_FAILURE
    }

    /**
     * Result of an authoritative movement update after content-verification against the recent predicted movement
     * history. The packet hook cancels vanilla handling for every non-pass result and only advances the position-codec
     * base when {@link #handled()} is true.
     */
    public enum AuthoritativeMovementDecision
    {
        PASS_THROUGH,
        /** Content matched an older predicted state; keep showing the newer preview, advance confirmed. */
        STALE_KEPT_PREVIEW,
        /** Content matched the active/pending preview; preview is now confirmed, no visual jump. */
        CONFIRMED_PREVIEW,
        /** Content matched no prediction; authoritative correction replaces the display directly. */
        REPLACED;

        public boolean handled()
        {
            return this != PASS_THROUGH;
        }
    }

    public static final long DEFAULT_PREVIEW_TTL_MILLIS = 5_000L;
    private static final int MAX_LOGGED_FAILURES = 16;
    private static final System.Logger LOG =
            System.getLogger("com.mmujtabamain.lmpmc.preview");

    private final PreviewEnvironment environment;
    private final PreviewClock clock;
    private final long previewTtlMillis;
    private final RemotePreviewOverlay overlay = new RemotePreviewOverlay();
    private final BlockPreviewStore blocks = new BlockPreviewStore();
    private final PreviewMetrics metrics = new PreviewMetrics();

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

    /** Snapshot of all block positions currently tracked by the overlay (active/pending/barrier). */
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
        if (publisherId < 0 || sequence < 0 || elementBytes == null
            || !PreviewElements.isCoveredStream(stream))
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID);
            return Outcome.DROPPED_INVALID;
        }
        Object decoded;
        try
        {
            decoded = switch (stream)
            {
                case PreviewElements.STREAM_MOVEMENT -> PreviewElements.decodeMovement(elementBytes);
                case PreviewElements.STREAM_BLOCK -> PreviewElements.decodeBlock(elementBytes);
                case PreviewElements.STREAM_STATUS -> PreviewElements.decodeStatus(elementBytes);
                default -> throw new IllegalArgumentException("unsupported stream " + stream);
            };
        }
        catch (Throwable failure)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID);
            return Outcome.DROPPED_INVALID;
        }

        StreamState streamState = overlay.getOrCreateStream(publisherId, stream);
        if (streamState == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_STREAM_BOUNDS);
            return Outcome.DROPPED_BOUNDS;
        }
        if (streamState.isCovered(sequence))
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_COVERED);
            return Outcome.DROPPED_COVERED;
        }
        if (streamState.isDuplicateOrLate(sequence))
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_DUPLICATE);
            return Outcome.DROPPED_DUPLICATE;
        }

        return switch (stream)
        {
            case PreviewElements.STREAM_MOVEMENT -> applyMovementPreview(
                    publisherId, sequence,
                    (MovementElement) decoded, streamState
            );
            case PreviewElements.STREAM_BLOCK -> applyBlockPreview(
                    publisherId, sequence,
                    (BlockElement) decoded, streamState
            );
            case PreviewElements.STREAM_STATUS -> applyStatusPreview(
                    publisherId, sequence,
                    (StatusElement) decoded, streamState
            );
            default -> Outcome.DROPPED_INVALID;
        };
    }

    private Outcome applyMovementPreview(int publisherId, long sequence, MovementElement element,
                                         StreamState streamState)
    {
        Target target = resolveTarget(publisherId);
        if (target.outcome != null)
        {
            return target.outcome;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(target.entityId);
        if (entry == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_PLAYER_BOUNDS);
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
            metrics.increment(PreviewMetrics.Counter.DROPPED_NO_TARGET);
            return Outcome.DROPPED_NO_TARGET;
        }
        MovementState state = MovementState.from(element);
        long now = nowForPolicy();
        if (slot.barrier != null)
        {
            if (!canQueuePending(slot, publisherId, sequence))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_BARRIER);
                return Outcome.DROPPED_BARRIER;
            }
            queuePendingUnchecked(slot, new Pending<>(sequence, publisherId, state, now));
            entry.recordMovement(sequence, state);
            streamState.recordSeen(sequence);
            metrics.increment(PreviewMetrics.Counter.QUEUED);
            return Outcome.QUEUED;
        }
        try
        {
            environment.applyMovementDirect(target.entityId, state);
        }
        catch (Throwable failure)
        {
            recordFailure("apply movement", failure);
            return Outcome.DROPPED_FAILURE;
        }
        slot.active = new Active<>(sequence, publisherId, state, now);
        entry.recordMovement(sequence, state);
        streamState.recordSeen(sequence);
        metrics.increment(PreviewMetrics.Counter.APPLIED);
        metrics.increment(PreviewMetrics.Counter.APPLIED_MOVEMENT);
        return Outcome.APPLIED;
    }

    private Outcome applyBlockPreview(int publisherId, long sequence, BlockElement element,
                                      StreamState streamState)
    {
        if (!publisherInCurrentLevel(publisherId))
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_WRONG_LEVEL);
            return Outcome.DROPPED_WRONG_LEVEL;
        }
        try
        {
            if (!environment.isBlockLoaded(element.blockPos()))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_UNLOADED_CHUNK);
                return Outcome.DROPPED_UNLOADED_CHUNK;
            }
            if (!environment.isValidBlockStateId(element.stateId()))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID_STATE);
                return Outcome.DROPPED_INVALID_STATE;
            }
            if (environment.isBlockEntityState(element.stateId()))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_BLOCK_ENTITY);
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
            metrics.increment(PreviewMetrics.Counter.DROPPED_BLOCK_BOUNDS);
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
            metrics.increment(PreviewMetrics.Counter.DROPPED_NO_TARGET);
            return Outcome.DROPPED_NO_TARGET;
        }
        if (load == Load.BLOCK_ENTITY)
        {
            blocks.removeIfCleared(element.blockPos());
            metrics.increment(PreviewMetrics.Counter.DROPPED_BLOCK_ENTITY);
            return Outcome.DROPPED_BLOCK_ENTITY;
        }
        long now = nowForPolicy();
        if (entry.barrier != null)
        {
            if (!canQueueBlockPending(entry, publisherId, sequence))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_BARRIER);
                return Outcome.DROPPED_BARRIER;
            }
            queueBlockPendingUnchecked(
                    entry,
                    new Pending<>(sequence, publisherId, element.stateId(), now)
            );
            streamState.recordSeen(sequence);
            metrics.increment(PreviewMetrics.Counter.QUEUED);
            return Outcome.QUEUED;
        }
        try
        {
            environment.applyBlockDirect(element.blockPos(), element.stateId());
        }
        catch (Throwable failure)
        {
            recordFailure("apply block", failure);
            blocks.removeIfCleared(element.blockPos());
            return Outcome.DROPPED_FAILURE;
        }
        entry.active = new Active<>(sequence, publisherId, element.stateId(), now);
        streamState.recordSeen(sequence);
        metrics.increment(PreviewMetrics.Counter.APPLIED);
        metrics.increment(PreviewMetrics.Counter.APPLIED_BLOCK);
        return Outcome.APPLIED;
    }

    private Outcome applyStatusPreview(int publisherId, long sequence, StatusElement element,
                                       StreamState streamState)
    {
        try
        {
            if (element.mainHand() != null
                && !environment.isValidEncodedStack(element.mainHand().bytes()))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID_STACK);
                return Outcome.DROPPED_INVALID_STACK;
            }
            if (element.offHand() != null
                && !environment.isValidEncodedStack(element.offHand().bytes()))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID_STACK);
                return Outcome.DROPPED_INVALID_STACK;
            }
        }
        catch (Throwable failure)
        {
            recordFailure("validate status stack", failure);
            return Outcome.DROPPED_FAILURE;
        }
        Target target = resolveTarget(publisherId);
        if (target.outcome != null)
        {
            return target.outcome;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(target.entityId);
        if (entry == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_PLAYER_BOUNDS);
            return Outcome.DROPPED_BOUNDS;
        }
        Load load = ensureStatusConfirmed(entry, target.entityId);
        if (load == Load.FAILED)
        {
            return Outcome.DROPPED_FAILURE;
        }
        if (load == Load.MISSING)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_NO_TARGET);
            return Outcome.DROPPED_NO_TARGET;
        }

        Slot<Integer> living = entry.livingFlags;
        Slot<EncodedStack> main = entry.mainHand;
        Slot<EncodedStack> off = entry.offHand;
        boolean hasMain = element.mainHand() != null;
        boolean hasOff = element.offHand() != null;

        boolean queueLiving = living.barrier != null;
        boolean queueMain = hasMain && main.barrier != null;
        boolean queueOff = hasOff && off.barrier != null;
        if ((queueLiving && !canQueuePending(living, publisherId, sequence))
            || (queueMain && !canQueuePending(main, publisherId, sequence))
            || (queueOff && !canQueuePending(off, publisherId, sequence)))
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_BARRIER);
            return Outcome.DROPPED_BARRIER;
        }
        boolean applyLiving = !queueLiving;
        boolean applyMain = hasMain && !queueMain;
        boolean applyOff = hasOff && !queueOff;

        final int previousLiving = living.active != null ? living.active.value : living.confirmed;
        final boolean livingHadActive = living.active != null;
        final EncodedStack previousMain = main.active != null ? main.active.value : main.confirmed;
        final boolean mainHadActive = main.active != null;
        final EncodedStack previousOff = off.active != null ? off.active.value : off.confirmed;
        final boolean offHadActive = off.active != null;

        List<Runnable> rollbacks = new ArrayList<>(3);
        try
        {
            if (applyLiving)
            {
                environment.applyLivingFlagsDirect(target.entityId, element.livingFlags());
                final int prior = previousLiving;
                final boolean hadActive = livingHadActive;
                rollbacks.add(() ->
                              {
                                  if (hadActive)
                                  {
                                      environment.applyLivingFlagsDirect(target.entityId, prior);
                                  }
                                  else
                                  {
                                      environment.restoreLivingFlagsDirect(target.entityId, prior);
                                  }
                              });
            }
            if (applyMain)
            {
                environment.applyHandDirect(
                        target.entityId, Hand.MAIN_HAND,
                        element.mainHand().bytes()
                );
                final byte[] prior = previousMain.bytes();
                final boolean hadActive = mainHadActive;
                rollbacks.add(() ->
                              {
                                  if (hadActive)
                                  {
                                      environment.applyHandDirect(target.entityId, Hand.MAIN_HAND, prior);
                                  }
                                  else
                                  {
                                      environment.restoreHandDirect(target.entityId, Hand.MAIN_HAND, prior);
                                  }
                              });
            }
            if (applyOff)
            {
                environment.applyHandDirect(
                        target.entityId, Hand.OFF_HAND,
                        element.offHand().bytes()
                );
                final byte[] prior = previousOff.bytes();
                final boolean hadActive = offHadActive;
                rollbacks.add(() ->
                              {
                                  if (hadActive)
                                  {
                                      environment.applyHandDirect(target.entityId, Hand.OFF_HAND, prior);
                                  }
                                  else
                                  {
                                      environment.restoreHandDirect(target.entityId, Hand.OFF_HAND, prior);
                                  }
                              });
            }
        }
        catch (Throwable failure)
        {
            recordFailure("apply status", failure);
            runRollbacks(rollbacks);
            return Outcome.DROPPED_FAILURE;
        }

        long now = nowForPolicy();
        if (applyLiving)
        {
            living.active = new Active<>(sequence, publisherId, element.livingFlags(), now);
        }
        if (applyMain)
        {
            main.active = new Active<>(sequence, publisherId, element.mainHand(), now);
        }
        if (applyOff)
        {
            off.active = new Active<>(sequence, publisherId, element.offHand(), now);
        }
        if (queueLiving)
        {
            queuePendingUnchecked(
                    living,
                    new Pending<>(sequence, publisherId, element.livingFlags(), now)
            );
        }
        if (queueMain)
        {
            queuePendingUnchecked(
                    main,
                    new Pending<>(sequence, publisherId, element.mainHand(), now)
            );
        }
        if (queueOff)
        {
            queuePendingUnchecked(
                    off,
                    new Pending<>(sequence, publisherId, element.offHand(), now)
            );
        }
        streamState.recordSeen(sequence);
        boolean appliedAny = applyLiving || applyMain || applyOff;
        boolean queuedAny = queueLiving || queueMain || queueOff;
        if (appliedAny)
        {
            metrics.increment(PreviewMetrics.Counter.APPLIED);
            metrics.increment(PreviewMetrics.Counter.APPLIED_STATUS);
        }
        if (queuedAny)
        {
            metrics.increment(PreviewMetrics.Counter.QUEUED);
        }
        return appliedAny ? Outcome.APPLIED : Outcome.QUEUED;
    }

    // ---------------------------------------------------------------------
    // Authoritative replacements (direct, no interpolation/smoothing)
    // ---------------------------------------------------------------------

    private static final double MOVEMENT_POSITION_EPSILON = 0.02;
    private static final float MOVEMENT_ROTATION_EPSILON = 2.0F;

    /**
     * Content check for one predicted movement state. Server movement deltas/rotations are quantized, so compare
     * position/rotation within small tolerances; flags and head yaw are carried separately and are not part of the
     * movement-packet identity.
     */
    static boolean sameMovementData(MovementState a, MovementState b)
    {
        if (a == null || b == null) return false;
        return samePosition(a, b) && sameRotation(a, b);
    }

    static boolean samePosition(MovementState a, MovementState b)
    {
        if (a == null || b == null) return false;
        return Math.abs(a.x() - b.x()) <= MOVEMENT_POSITION_EPSILON
               && Math.abs(a.y() - b.y()) <= MOVEMENT_POSITION_EPSILON
               && Math.abs(a.z() - b.z()) <= MOVEMENT_POSITION_EPSILON;
    }

    static boolean sameRotation(MovementState a, MovementState b)
    {
        if (a == null || b == null) return false;
        return angleClose(a.yRot(), b.yRot()) && angleClose(a.xRot(), b.xRot());
    }

    private static boolean angleClose(float a, float b)
    {
        double diff = Math.abs(a - b) % 360.0;
        if (diff > 180.0) diff = 360.0 - diff;
        return diff <= MOVEMENT_ROTATION_EPSILON;
    }

    public boolean onAuthoritativeMovement(int entityId, AuthoritativeMovement update)
    {
        return onAuthoritativeMovementChecked(entityId, update).handled();
    }

    /**
     * Authoritative movement with content verification. Recent preview states are kept with their stream sequence ids:
     * incoming server data is matched by its contents (position/rotation), not merely assumed correct from coverage or
     * arrival order. A match for an older prediction advances the server-confirmed base/box but keeps the newer preview
     * displayed; a match for the active preview confirms it without a visual jump; only unrecognised data performs a
     * direct authoritative correction.
     */
    public AuthoritativeMovementDecision onAuthoritativeMovementChecked(int entityId,
                                                                        AuthoritativeMovement update)
    {
        if (entityId < 0 || update == null)
        {
            return AuthoritativeMovementDecision.PASS_THROUGH;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(entityId);
        if (entry == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_PLAYER_BOUNDS);
            return AuthoritativeMovementDecision.PASS_THROUGH;
        }
        Slot<MovementState> slot = entry.movement;
        Load load = ensureMovementConfirmed(entry, entityId);
        if (load == Load.FAILED)
        {
            return AuthoritativeMovementDecision.PASS_THROUGH;
        }
        MovementState base = load == Load.OK ? slot.confirmed : null;
        if (base == null && isCompleteMovement(update))
        {
            base = new MovementState(0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 0);
        }
        long now = nowForPolicy();
        Active<MovementState> activeBefore = slot.active;
        Pending<MovementState> pendingBefore = slot.pending;
        boolean hadOverlay = activeBefore != null || pendingBefore != null;
        Integer droppedPublisher = droppedPublisherOf(activeBefore, pendingBefore);
        if (base == null)
        {
            raiseBarrier(slot, PreviewElements.STREAM_MOVEMENT, droppedPublisher, now);
            return AuthoritativeMovementDecision.PASS_THROUGH;
        }
        MovementState merged;
        try
        {
            merged = update.applyTo(base);
        }
        catch (Throwable failure)
        {
            recordFailure("merge authoritative movement", failure);
            return AuthoritativeMovementDecision.PASS_THROUGH;
        }

        if (!hadOverlay)
        {
            boolean positionChanged = update.hasPosition() && !samePosition(base, merged);
            slot.confirmed = merged;
            slot.hasConfirmed = true;
            entry.movementHistory.clear();
            // Stationary periodic syncs and flags/rotation-only vanilla updates do not conflict
            // with a fresh preview arriving after idle; only a real position authority update
            // raises a barrier until coverage settles it. Existing barriers are left untouched.
            if (positionChanged)
            {
                raiseBarrier(slot, PreviewElements.STREAM_MOVEMENT, droppedPublisher, now);
            }
            return AuthoritativeMovementDecision.PASS_THROUGH;
        }

        // Rotation/head/flags-only updates carry no new position identity: advance the
        // server-confirmed fields during an active preview, but never rewind the previewed pose.
        if (!update.hasPosition())
        {
            slot.confirmed = merged;
            slot.hasConfirmed = true;
            // A rotation-only packet can confirm an in-place preview once the server matches it.
            if (update.hasRotation() && activeBefore != null
                && samePosition(activeBefore.value, merged)
                && sameRotation(activeBefore.value, merged))
            {
                slot.active = null;
                slot.pending = null;
                entry.movementHistory.clear();
                metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_CONFIRMED);
                return AuthoritativeMovementDecision.CONFIRMED_PREVIEW;
            }
            metrics.increment(PreviewMetrics.Counter.STALE_AUTHORITATIVE_SKIPPED);
            return AuthoritativeMovementDecision.STALE_KEPT_PREVIEW;
        }

        if (activeBefore != null && sameMovementData(activeBefore.value, merged))
        {
            // The server confirmed the active preview. Keep the already displayed/interpolated
            // pose (no snap or animation reset); later authoritative packets handle vanilla.
            slot.confirmed = merged;
            slot.hasConfirmed = true;
            slot.active = null;
            slot.pending = null;
            entry.movementHistory.clear();
            metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_CONFIRMED);
            return AuthoritativeMovementDecision.CONFIRMED_PREVIEW;
        }

        if (pendingBefore != null && sameMovementData(pendingBefore.value, merged))
        {
            slot.confirmed = merged;
            slot.hasConfirmed = true;
            slot.active = null;
            slot.pending = null;
            entry.movementHistory.clear();
            boolean applied = applyAuthoritativeMovement(entityId, merged);
            metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_CONFIRMED);
            return applied ? AuthoritativeMovementDecision.CONFIRMED_PREVIEW
                           : AuthoritativeMovementDecision.STALE_KEPT_PREVIEW;
        }

        long referenceSequence = activeBefore != null ? activeBefore.sequence
                                                      : pendingBefore != null ? pendingBefore.sequence : Long.MAX_VALUE;
        if (consumeOlderPrediction(entry, merged, referenceSequence))
        {
            // The server is still catching up through positions we already predicted and
            // displayed ahead of it. Advance only the confirmed base/box, keep the preview pose.
            slot.confirmed = merged;
            slot.hasConfirmed = true;
            metrics.increment(PreviewMetrics.Counter.STALE_AUTHORITATIVE_SKIPPED);
            return AuthoritativeMovementDecision.STALE_KEPT_PREVIEW;
        }

        // Content differs from every unconsumed recent predicted state: a real authoritative
        // correction. Replace directly and suppress stale previews behind the barrier.
        slot.confirmed = merged;
        slot.hasConfirmed = true;
        slot.active = null;
        slot.pending = null;
        entry.movementHistory.clear();
        boolean applied = false;
        try
        {
            environment.applyMovementAuthoritativeDirect(entityId, merged);
            applied = true;
        }
        catch (Throwable failure)
        {
            recordFailure("authoritative movement", failure);
        }
        raiseBarrier(slot, PreviewElements.STREAM_MOVEMENT, droppedPublisher, now);
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_REPLACEMENTS);
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_MOVEMENT);
        return applied ? AuthoritativeMovementDecision.REPLACED
                       : AuthoritativeMovementDecision.PASS_THROUGH;
    }

    private boolean applyAuthoritativeMovement(int entityId, MovementState merged)
    {
        try
        {
            environment.applyMovementAuthoritativeDirect(entityId, merged);
            return true;
        }
        catch (Throwable failure)
        {
            recordFailure("confirm authoritative movement", failure);
            return false;
        }
    }

    /**
     * Consumes the oldest unconsumed predictions (in publisher sequence order) up to and including the first one whose
     * content matches the server state. Ordered consumption keeps a correction that returns to an already-consumed pose
     * from being mistaken for a stale duplicate, while still tolerating server broadcasts that skip intermediate
     * predictions.
     */
    private static boolean consumeOlderPrediction(PlayerEntry entry, MovementState merged,
                                                  long referenceSequence)
    {
        while (!entry.movementHistory.isEmpty())
        {
            MovementRecord head = entry.movementHistory.peekFirst();
            if (head.sequence() >= referenceSequence) break;
            entry.movementHistory.removeFirst();
            if (sameMovementData(head.state(), merged)) return true;
        }
        return false;
    }

    /**
     * Re-applies the active preview's movement pose/flags to the entity after vanilla applied a delayed
     * shared-flags/pose entity-data update. Position interpolation is left untouched.
     */
    public void reapplyActiveMovementPose(int entityId)
    {
        PlayerEntry entry = overlay.player(entityId);
        if (entry == null || entry.movement.active == null) return;
        try
        {
            environment.applyMovementPoseDirect(entityId, entry.movement.active.value);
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
            metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID);
            return false;
        }
    }

    public boolean onAuthoritativeLivingFlags(int entityId, int livingFlags)
    {
        if (entityId < 0 || livingFlags < 0
            || (livingFlags & ~StatusElement.LIVING_FLAG_MASK) != 0)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID);
            return false;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(entityId);
        if (entry == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_PLAYER_BOUNDS);
            return false;
        }
        Slot<Integer> slot = entry.livingFlags;
        long now = nowForPolicy();
        Active<Integer> activeBefore = slot.active;
        Pending<Integer> pendingBefore = slot.pending;
        Integer droppedPublisher = droppedPublisherOf(activeBefore, pendingBefore);
        slot.confirmed = livingFlags;
        slot.hasConfirmed = true;
        slot.active = null;
        slot.pending = null;
        raiseBarrier(slot, PreviewElements.STREAM_STATUS, droppedPublisher, now);
        if (activeBefore == null && pendingBefore == null)
        {
            return false;
        }
        boolean applied = false;
        if (activeBefore != null)
        {
            try
            {
                environment.applyLivingFlagsDirect(entityId, livingFlags);
                applied = true;
            }
            catch (Throwable failure)
            {
                recordFailure("authoritative living flags", failure);
            }
        }
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_REPLACEMENTS);
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_STATUS);
        return applied;
    }

    public boolean onAuthoritativeHand(int entityId, Hand hand, byte[] encodedStack)
    {
        if (entityId < 0 || hand == null || encodedStack == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID);
            return false;
        }
        EncodedStack stack;
        try
        {
            stack = EncodedStack.ofConfirmed(encodedStack);
        }
        catch (Throwable failure)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID);
            return false;
        }
        PlayerEntry entry = overlay.getOrCreatePlayer(entityId);
        if (entry == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_PLAYER_BOUNDS);
            return false;
        }
        Slot<EncodedStack> slot = entry.handSlot(hand);
        long now = nowForPolicy();
        Active<EncodedStack> activeBefore = slot.active;
        Pending<EncodedStack> pendingBefore = slot.pending;
        Integer droppedPublisher = droppedPublisherOf(activeBefore, pendingBefore);
        slot.confirmed = stack;
        slot.hasConfirmed = true;
        slot.active = null;
        slot.pending = null;
        raiseBarrier(slot, PreviewElements.STREAM_STATUS, droppedPublisher, now);
        if (activeBefore == null && pendingBefore == null)
        {
            return false;
        }
        boolean applied = false;
        if (activeBefore != null)
        {
            try
            {
                environment.applyHandDirect(entityId, hand, stack.bytes());
                applied = true;
            }
            catch (Throwable failure)
            {
                recordFailure("authoritative hand", failure);
            }
        }
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_REPLACEMENTS);
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_STATUS);
        return applied;
    }

    public boolean onAuthoritativeBlockUpdate(long blockPos, int newStateId)
    {
        if (newStateId < 0)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_INVALID);
            return false;
        }
        Entry entry = blocks.getOrCreate(blockPos);
        if (entry == null)
        {
            metrics.increment(PreviewMetrics.Counter.DROPPED_BLOCK_BOUNDS);
            return false;
        }
        long now = nowForPolicy();
        Active<Integer> activeBefore = entry.active;
        Pending<Integer> pendingBefore = entry.pending;
        Integer droppedPublisher = droppedPublisherOf(activeBefore, pendingBefore);
        entry.confirmedStateId = newStateId;
        entry.hasConfirmed = true;
        entry.active = null;
        entry.pending = null;
        raiseBlockBarrier(entry, PreviewElements.STREAM_BLOCK, droppedPublisher, now);
        if (activeBefore == null && pendingBefore == null)
        {
            return false;
        }
        boolean applied = false;
        try
        {
            environment.applyBlockAuthoritativeDirect(blockPos, newStateId);
            applied = true;
        }
        catch (Throwable failure)
        {
            recordFailure("authoritative block", failure);
        }
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_REPLACEMENTS);
        metrics.increment(PreviewMetrics.Counter.AUTHORITATIVE_BLOCK);
        return applied;
    }

    // ---------------------------------------------------------------------
    // Coverage settlement
    // ---------------------------------------------------------------------

    public void onCoverage(int publisherId, int stream, long coverageSequence)
    {
        if (publisherId < 0 || coverageSequence < 0
            || !PreviewElements.isCoveredStream(stream))
        {
            return;
        }
        long threshold = coverageSequence;
        StreamState streamState = overlay.stream(publisherId, stream);
        if (streamState == null)
        {
            streamState = overlay.getOrCreateStream(publisherId, stream);
        }
        if (streamState != null)
        {
            streamState.recordCoverage(coverageSequence);
            threshold = Math.max(threshold, streamState.coverage);
        }
        long now = nowForPolicy();
        if (stream == PreviewElements.STREAM_MOVEMENT)
        {
            for (PlayerEntry entry : overlay.players())
            {
                handleFieldCoverage(
                        entry.entityId, entry.movement, PreviewElements.STREAM_MOVEMENT,
                        publisherId, threshold, now,
                        (id, value) -> environment.restoreMovementDirect(id, value),
                        (id, value) -> environment.applyMovementDirect(id, value), false
                );
                if (entry.movement.active == null && entry.movement.pending == null)
                {
                    entry.movementHistory.clear();
                }
            }
        }
        else if (stream == PreviewElements.STREAM_STATUS)
        {
            for (PlayerEntry entry : overlay.players())
            {
                handleFieldCoverage(
                        entry.entityId, entry.livingFlags,
                        PreviewElements.STREAM_STATUS, publisherId, threshold, now,
                        (id, value) -> environment.restoreLivingFlagsDirect(id, value),
                        (id, value) -> environment.applyLivingFlagsDirect(id, value), true
                );
                handleFieldCoverage(
                        entry.entityId, entry.mainHand,
                        PreviewElements.STREAM_STATUS, publisherId, threshold, now,
                        (id, value) -> environment.restoreHandDirect(
                                id, Hand.MAIN_HAND,
                                value.bytes()
                        ),
                        (id, value) -> environment.applyHandDirect(
                                id, Hand.MAIN_HAND,
                                value.bytes()
                        ), true
                );
                handleFieldCoverage(
                        entry.entityId, entry.offHand,
                        PreviewElements.STREAM_STATUS, publisherId, threshold, now,
                        (id, value) -> environment.restoreHandDirect(
                                id, Hand.OFF_HAND,
                                value.bytes()
                        ),
                        (id, value) -> environment.applyHandDirect(
                                id, Hand.OFF_HAND,
                                value.bytes()
                        ), true
                );
            }
        }
        else if (stream == PreviewElements.STREAM_BLOCK)
        {
            for (Entry entry : blocks.entries())
            {
                handleBlockCoverage(entry, publisherId, threshold, now);
            }
        }
    }

    private <T> void handleFieldCoverage(int entityId, Slot<T> slot, int stream,
                                         int publisherId, long coverage, long now, StreamAction<T> restoreAction,
                                         StreamAction<T> applyAction, boolean status)
    {
        Active<T> active = slot.active;
        if (active != null && active.publisherId == publisherId && active.sequence <= coverage)
        {
            if (slot.hasConfirmed)
            {
                boolean restored = false;
                try
                {
                    restoreAction.call(entityId, slot.confirmed);
                    restored = true;
                }
                catch (Throwable failure)
                {
                    recordFailure(status ? "restore status field" : "restore movement", failure);
                }
                if (restored)
                {
                    metrics.increment(PreviewMetrics.Counter.RESTORED);
                    metrics.increment(status ? PreviewMetrics.Counter.RESTORED_STATUS
                                             : PreviewMetrics.Counter.RESTORED_MOVEMENT);
                    metrics.increment(PreviewMetrics.Counter.RESTORED_BY_COVERAGE);
                }
            }
            slot.active = null;
        }
        Barrier barrier = slot.barrier;
        if (barrier == null || barrier.stream != stream
            || (barrier.publisherId != null && barrier.publisherId != publisherId))
        {
            return;
        }
        Pending<T> pending = slot.pending;
        if (pending != null && pending.publisherId != publisherId)
        {
            return;
        }
        if (pending == null)
        {
            slot.barrier = null;
            return;
        }
        if (pending.sequence <= coverage)
        {
            slot.pending = null;
            slot.barrier = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_COVERED);
            return;
        }
        slot.pending = null;
        slot.barrier = null;
        if (!slot.hasConfirmed)
        {
            return;
        }
        boolean applied = false;
        try
        {
            applyAction.call(entityId, pending.value);
            applied = true;
        }
        catch (Throwable failure)
        {
            recordFailure("apply pending field", failure);
        }
        if (applied)
        {
            slot.active = new Active<>(pending.sequence, pending.publisherId, pending.value, now);
            metrics.increment(PreviewMetrics.Counter.APPLIED);
            metrics.increment(status ? PreviewMetrics.Counter.APPLIED_STATUS
                                     : PreviewMetrics.Counter.APPLIED_MOVEMENT);
        }
    }

    private void handleBlockCoverage(Entry entry, int publisherId, long coverage, long now)
    {
        Active<Integer> active = entry.active;
        if (active != null && active.publisherId == publisherId && active.sequence <= coverage)
        {
            if (entry.hasConfirmed)
            {
                boolean restored = false;
                try
                {
                    environment.restoreBlockDirect(entry.blockPos, entry.confirmedStateId);
                    restored = true;
                }
                catch (Throwable failure)
                {
                    recordFailure("restore block", failure);
                }
                if (restored)
                {
                    metrics.increment(PreviewMetrics.Counter.RESTORED);
                    metrics.increment(PreviewMetrics.Counter.RESTORED_BLOCK);
                    metrics.increment(PreviewMetrics.Counter.RESTORED_BY_COVERAGE);
                }
            }
            entry.active = null;
        }
        Barrier barrier = entry.barrier;
        if (barrier != null && barrier.stream == PreviewElements.STREAM_BLOCK
            && (barrier.publisherId == null || barrier.publisherId == publisherId))
        {
            Pending<Integer> pending = entry.pending;
            if (pending != null && pending.publisherId != publisherId)
            {
                blocks.removeIfCleared(entry.blockPos);
                return;
            }
            if (pending == null)
            {
                entry.barrier = null;
            }
            else if (pending.sequence <= coverage)
            {
                entry.pending = null;
                entry.barrier = null;
                metrics.increment(PreviewMetrics.Counter.DROPPED_COVERED);
            }
            else
            {
                entry.pending = null;
                entry.barrier = null;
                if (entry.hasConfirmed)
                {
                    boolean applied = false;
                    try
                    {
                        environment.applyBlockDirect(entry.blockPos, pending.value);
                        applied = true;
                    }
                    catch (Throwable failure)
                    {
                        recordFailure("apply pending block", failure);
                    }
                    if (applied)
                    {
                        entry.active = new Active<>(
                                pending.sequence, pending.publisherId,
                                pending.value, now
                        );
                        metrics.increment(PreviewMetrics.Counter.APPLIED);
                        metrics.increment(PreviewMetrics.Counter.APPLIED_BLOCK);
                    }
                }
            }
        }
        blocks.removeIfCleared(entry.blockPos);
    }

    // ---------------------------------------------------------------------
    // Expiry, discard, revocation and session/lifecycle resets
    // ---------------------------------------------------------------------

    public void tick()
    {
        expireStale(nowForPolicy());
    }

    public void expireStale(long nowMillis)
    {
        for (PlayerEntry entry : overlay.players())
        {
            expireStaleMovement(entry, nowMillis);
            expireStaleField(
                    entry.entityId, entry.livingFlags, nowMillis,
                    (id, value) -> environment.restoreLivingFlagsDirect(id, value)
            );
            expireStaleHand(entry, Hand.MAIN_HAND, nowMillis);
            expireStaleHand(entry, Hand.OFF_HAND, nowMillis);
        }
        for (Entry entry : blocks.entries())
        {
            expireStaleBlock(entry, nowMillis);
        }
    }

    private void expireStaleMovement(PlayerEntry entry, long nowMillis)
    {
        Slot<MovementState> slot = entry.movement;
        if (slot.active != null && nowMillis - slot.active.appliedAtMillis >= previewTtlMillis)
        {
            restoreMovementActive(entry, PreviewMetrics.Counter.RESTORED_BY_EXPIRY);
        }
        if (slot.pending != null && nowMillis - slot.pending.queuedAtMillis >= previewTtlMillis)
        {
            slot.pending = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_EXPIRED);
            slot.barrier = null;
        }
        if (slot.barrier != null && slot.pending == null
            && nowMillis - slot.barrier.startedAtMillis >= previewTtlMillis)
        {
            slot.barrier = null;
        }
    }

    private <T> void expireStaleField(int entityId, Slot<T> slot, long nowMillis,
                                      StreamAction<T> restoreAction)
    {
        if (slot.active != null && nowMillis - slot.active.appliedAtMillis >= previewTtlMillis)
        {
            restoreFieldActive(
                    entityId, slot, restoreAction,
                    PreviewMetrics.Counter.RESTORED_BY_EXPIRY
            );
        }
        if (slot.pending != null && nowMillis - slot.pending.queuedAtMillis >= previewTtlMillis)
        {
            slot.pending = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_EXPIRED);
            slot.barrier = null;
        }
        if (slot.barrier != null && slot.pending == null
            && nowMillis - slot.barrier.startedAtMillis >= previewTtlMillis)
        {
            slot.barrier = null;
        }
    }

    private void expireStaleHand(PlayerEntry entry, Hand hand, long nowMillis)
    {
        expireStaleField(
                entry.entityId, entry.handSlot(hand), nowMillis,
                (id, value) -> environment.restoreHandDirect(id, hand, value.bytes())
        );
    }

    private void expireStaleBlock(Entry entry, long nowMillis)
    {
        if (entry.active != null
            && nowMillis - entry.active.appliedAtMillis >= previewTtlMillis)
        {
            restoreBlockActive(entry, PreviewMetrics.Counter.RESTORED_BY_EXPIRY);
        }
        if (entry.pending != null
            && nowMillis - entry.pending.queuedAtMillis >= previewTtlMillis)
        {
            entry.pending = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_EXPIRED);
            entry.barrier = null;
        }
        if (entry.barrier != null && entry.pending == null
            && nowMillis - entry.barrier.startedAtMillis >= previewTtlMillis)
        {
            entry.barrier = null;
        }
        blocks.removeIfCleared(entry.blockPos);
    }

    public void onExpire(int publisherId, int stream, long upToSequence)
    {
        if (publisherId < 0 || upToSequence < 0 || !PreviewElements.isCoveredStream(stream))
        {
            return;
        }
        expireByFilter(publisherId, stream, upToSequence);
    }

    public void onDiscard(int publisherId, int stream)
    {
        if (publisherId < 0 || !PreviewElements.isCoveredStream(stream))
        {
            return;
        }
        expireByFilter(publisherId, stream, Long.MAX_VALUE);
        clearBoundBarriers(publisherId, stream);
    }

    private void expireByFilter(int publisherId, int stream, long upToSequence)
    {
        if (stream == PreviewElements.STREAM_MOVEMENT)
        {
            for (PlayerEntry entry : overlay.players())
            {
                Slot<MovementState> slot = entry.movement;
                if (slot.active != null && slot.active.publisherId == publisherId
                    && slot.active.sequence <= upToSequence)
                {
                    restoreMovementActive(entry, PreviewMetrics.Counter.RESTORED_BY_EXPIRY);
                }
                expireFilteredPending(slot, publisherId, upToSequence);
            }
        }
        else if (stream == PreviewElements.STREAM_STATUS)
        {
            for (PlayerEntry entry : overlay.players())
            {
                Slot<Integer> living = entry.livingFlags;
                if (living.active != null && living.active.publisherId == publisherId
                    && living.active.sequence <= upToSequence)
                {
                    restoreFieldActive(
                            entry.entityId, living,
                            (id, value) -> environment.restoreLivingFlagsDirect(id, value),
                            PreviewMetrics.Counter.RESTORED_BY_EXPIRY
                    );
                }
                expireFilteredPending(living, publisherId, upToSequence);
                expireFilteredHand(entry, Hand.MAIN_HAND, publisherId, upToSequence);
                expireFilteredHand(entry, Hand.OFF_HAND, publisherId, upToSequence);
            }
        }
        else if (stream == PreviewElements.STREAM_BLOCK)
        {
            for (Entry entry : blocks.entries())
            {
                expireFilteredBlock(entry, publisherId, upToSequence);
            }
        }
    }

    private void expireFilteredHand(PlayerEntry entry, Hand hand, int publisherId,
                                    long upToSequence)
    {
        Slot<EncodedStack> slot = entry.handSlot(hand);
        if (slot.active != null && slot.active.publisherId == publisherId
            && slot.active.sequence <= upToSequence)
        {
            restoreFieldActive(
                    entry.entityId, slot,
                    (id, value) -> environment.restoreHandDirect(id, hand, value.bytes()),
                    PreviewMetrics.Counter.RESTORED_BY_EXPIRY
            );
        }
        expireFilteredPending(slot, publisherId, upToSequence);
    }

    private void expireFilteredPending(Slot<?> slot, int publisherId, long upToSequence)
    {
        if (slot.pending != null && slot.pending.publisherId == publisherId
            && slot.pending.sequence <= upToSequence)
        {
            slot.pending = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_EXPIRED);
        }
    }

    private void expireFilteredBlock(Entry entry, int publisherId, long upToSequence)
    {
        Active<Integer> active = entry.active;
        if (active != null && active.publisherId == publisherId
            && active.sequence <= upToSequence)
        {
            restoreBlockActive(entry, PreviewMetrics.Counter.RESTORED_BY_EXPIRY);
        }
        if (entry.pending != null && entry.pending.publisherId == publisherId
            && entry.pending.sequence <= upToSequence)
        {
            entry.pending = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_EXPIRED);
        }
        blocks.removeIfCleared(entry.blockPos);
    }

    private void clearBoundBarriers(int publisherId, int stream)
    {
        for (PlayerEntry entry : overlay.players())
        {
            clearBoundBarrier(entry.movement, publisherId, stream);
            clearBoundBarrier(entry.livingFlags, publisherId, stream);
            clearBoundBarrier(entry.mainHand, publisherId, stream);
            clearBoundBarrier(entry.offHand, publisherId, stream);
        }
        for (Entry entry : blocks.entries())
        {
            if (entry.barrier != null && entry.barrier.stream == stream
                && entry.barrier.publisherId != null
                && entry.barrier.publisherId == publisherId)
            {
                entry.barrier = null;
            }
            blocks.removeIfCleared(entry.blockPos);
        }
    }

    private void clearBoundBarrier(Slot<?> slot, int publisherId, int stream)
    {
        if (slot.barrier != null && slot.barrier.stream == stream
            && slot.barrier.publisherId != null && slot.barrier.publisherId == publisherId)
        {
            slot.barrier = null;
        }
    }

    public void onRouteLoss(int publisherId)
    {
        if (publisherId < 0)
        {
            return;
        }
        for (PlayerEntry entry : overlay.players())
        {
            restoreMovementActiveForPublisher(entry, publisherId);
            restoreStatusForPublisher(entry, publisherId);
        }
        for (Entry entry : blocks.entries())
        {
            Active<Integer> active = entry.active;
            if (active != null && active.publisherId == publisherId)
            {
                restoreBlockActive(entry, PreviewMetrics.Counter.RESTORED_BY_REVOKE);
            }
            if (entry.pending != null && entry.pending.publisherId == publisherId)
            {
                entry.pending = null;
                metrics.increment(PreviewMetrics.Counter.DROPPED_REVOKED);
            }
            if (entry.barrier != null && entry.barrier.publisherId != null
                && entry.barrier.publisherId == publisherId)
            {
                entry.barrier = null;
            }
            blocks.removeIfCleared(entry.blockPos);
        }
    }

    private void restoreMovementActiveForPublisher(PlayerEntry entry, int publisherId)
    {
        Slot<MovementState> slot = entry.movement;
        if (slot.active != null && slot.active.publisherId == publisherId)
        {
            restoreMovementActive(entry, PreviewMetrics.Counter.RESTORED_BY_REVOKE);
        }
        if (slot.pending != null && slot.pending.publisherId == publisherId)
        {
            slot.pending = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_REVOKED);
        }
        if (slot.barrier != null && slot.barrier.publisherId != null
            && slot.barrier.publisherId == publisherId)
        {
            slot.barrier = null;
        }
        entry.movementHistory.clear();
    }

    private void restoreStatusForPublisher(PlayerEntry entry, int publisherId)
    {
        Slot<Integer> living = entry.livingFlags;
        if (living.active != null && living.active.publisherId == publisherId)
        {
            restoreFieldActive(
                    entry.entityId, living,
                    (id, value) -> environment.restoreLivingFlagsDirect(id, value),
                    PreviewMetrics.Counter.RESTORED_BY_REVOKE
            );
        }
        dropPublisherPendingAndBarrier(living, publisherId);
        restoreHandForPublisher(entry, Hand.MAIN_HAND, publisherId);
        restoreHandForPublisher(entry, Hand.OFF_HAND, publisherId);
    }

    private void restoreHandForPublisher(PlayerEntry entry, Hand hand, int publisherId)
    {
        Slot<EncodedStack> slot = entry.handSlot(hand);
        if (slot.active != null && slot.active.publisherId == publisherId)
        {
            restoreFieldActive(
                    entry.entityId, slot,
                    (id, value) -> environment.restoreHandDirect(id, hand, value.bytes()),
                    PreviewMetrics.Counter.RESTORED_BY_REVOKE
            );
        }
        dropPublisherPendingAndBarrier(slot, publisherId);
    }

    private void dropPublisherPendingAndBarrier(Slot<?> slot, int publisherId)
    {
        if (slot.pending != null && slot.pending.publisherId == publisherId)
        {
            slot.pending = null;
            metrics.increment(PreviewMetrics.Counter.DROPPED_REVOKED);
        }
        if (slot.barrier != null && slot.barrier.publisherId != null
            && slot.barrier.publisherId == publisherId)
        {
            slot.barrier = null;
        }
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
        restoreAll(PreviewMetrics.Counter.RESTORED_BY_RESET);
        overlay.clearPlayers();
        blocks.clear();
    }

    public void onServerPause()
    {
        restoreAll(PreviewMetrics.Counter.RESTORED_BY_RESET);
        overlay.clearPlayers();
        blocks.clear();
    }

    public void onRespawn()
    {
        resetSession();
    }

    public void onDimensionChange()
    {
        resetSession();
    }

    public void onLevelUnload()
    {
        resetSession();
    }

    public void onDisconnect()
    {
        resetSession();
    }

    public void onSessionReset()
    {
        resetSession();
    }

    private void resetSession()
    {
        restoreAll(PreviewMetrics.Counter.RESTORED_BY_RESET);
        overlay.clear();
        blocks.clear();
    }

    public void onEntityRemoved(int entityId)
    {
        PlayerEntry entry = overlay.player(entityId);
        if (entry == null)
        {
            return;
        }
        restoreMovementActive(entry, PreviewMetrics.Counter.RESTORED_BY_RESET);
        restoreFieldActive(
                entityId, entry.livingFlags,
                (id, value) -> environment.restoreLivingFlagsDirect(id, value),
                PreviewMetrics.Counter.RESTORED_BY_RESET
        );
        restoreFieldActive(
                entityId, entry.mainHand,
                (id, value) -> environment.restoreHandDirect(id, Hand.MAIN_HAND, value.bytes()),
                PreviewMetrics.Counter.RESTORED_BY_RESET
        );
        restoreFieldActive(
                entityId, entry.offHand,
                (id, value) -> environment.restoreHandDirect(id, Hand.OFF_HAND, value.bytes()),
                PreviewMetrics.Counter.RESTORED_BY_RESET
        );
        overlay.removePlayer(entityId);
    }

    public void onBlockUnload(long blockPos)
    {
        Entry entry = blocks.entry(blockPos);
        if (entry == null)
        {
            return;
        }
        restoreBlockActive(entry, PreviewMetrics.Counter.RESTORED_BY_RESET);
        entry.pending = null;
        entry.barrier = null;
        blocks.remove(blockPos);
    }

    public void onBlocksUnloaded(Collection<Long> blockPositions)
    {
        if (blockPositions == null)
        {
            return;
        }
        for (Long blockPos : blockPositions)
        {
            if (blockPos != null)
            {
                onBlockUnload(blockPos);
            }
        }
    }

    private void restoreAll(PreviewMetrics.Counter reason)
    {
        for (PlayerEntry entry : overlay.players())
        {
            restoreMovementActive(entry, reason);
            restoreFieldActive(
                    entry.entityId, entry.livingFlags,
                    (id, value) -> environment.restoreLivingFlagsDirect(id, value), reason
            );
            restoreFieldActive(
                    entry.entityId, entry.mainHand,
                    (id, value) -> environment.restoreHandDirect(id, Hand.MAIN_HAND, value.bytes()),
                    reason
            );
            restoreFieldActive(
                    entry.entityId, entry.offHand,
                    (id, value) -> environment.restoreHandDirect(id, Hand.OFF_HAND, value.bytes()),
                    reason
            );
            entry.movement.clearAll();
            entry.movementHistory.clear();
            entry.livingFlags.clearAll();
            entry.mainHand.clearAll();
            entry.offHand.clearAll();
        }
        for (Entry entry : blocks.entries())
        {
            restoreBlockActive(entry, reason);
            entry.pending = null;
            entry.barrier = null;
            entry.clearConfirmedCacheIfNoOverlay();
        }
    }

    // ---------------------------------------------------------------------
    // Pending/barrier and confirmed-state helpers
    // ---------------------------------------------------------------------

    private Target resolveTarget(int publisherId)
    {
        try
        {
            if (!environment.isPublisherInCurrentLevel(publisherId))
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_WRONG_LEVEL);
                return new Target(-1, Outcome.DROPPED_WRONG_LEVEL);
            }
            int entityId = environment.resolveRemotePlayerEntity(publisherId);
            if (entityId < 0)
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_NO_TARGET);
                return new Target(-1, Outcome.DROPPED_NO_TARGET);
            }
            if (entityId == environment.localPlayerEntityId())
            {
                metrics.increment(PreviewMetrics.Counter.DROPPED_LOCAL_PLAYER);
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
            entry.confirmedStateId = confirmed;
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

    private <T> boolean canQueuePending(Slot<T> slot, int publisherId, long sequence)
    {
        Barrier barrier = slot.barrier;
        if (barrier == null)
        {
            return false;
        }
        if (barrier.publisherId != null && barrier.publisherId != publisherId)
        {
            return false;
        }
        return slot.pending == null || slot.pending.sequence < sequence;
    }

    private <T> void queuePendingUnchecked(Slot<T> slot, Pending<T> pending)
    {
        Barrier barrier = slot.barrier;
        if (barrier.publisherId == null)
        {
            barrier.publisherId = pending.publisherId;
        }
        slot.pending = pending;
    }

    private boolean canQueueBlockPending(Entry entry, int publisherId, long sequence)
    {
        Barrier barrier = entry.barrier;
        if (barrier == null)
        {
            return false;
        }
        if (barrier.publisherId != null && barrier.publisherId != publisherId)
        {
            return false;
        }
        return entry.pending == null || entry.pending.sequence < sequence;
    }

    private void queueBlockPendingUnchecked(Entry entry, Pending<Integer> pending)
    {
        if (entry.barrier.publisherId == null)
        {
            entry.barrier.publisherId = pending.publisherId;
        }
        entry.pending = pending;
    }

    private static Integer droppedPublisherOf(Active<?> active, Pending<?> pending)
    {
        if (active != null)
        {
            return active.publisherId;
        }
        if (pending != null)
        {
            return pending.publisherId;
        }
        return null;
    }

    private void raiseBarrier(Slot<?> slot, int stream, Integer droppedPublisher, long now)
    {
        Integer publisher = droppedPublisher != null ? droppedPublisher
                                                     : (slot.barrier != null ? slot.barrier.publisherId : null);
        slot.barrier = new Barrier(stream, publisher, now);
    }

    private void raiseBlockBarrier(Entry entry, int stream, Integer droppedPublisher, long now)
    {
        Integer publisher = droppedPublisher != null ? droppedPublisher
                                                     : (entry.barrier != null ? entry.barrier.publisherId : null);
        entry.barrier = new Barrier(stream, publisher, now);
    }

    private void restoreMovementActive(PlayerEntry entry, PreviewMetrics.Counter reason)
    {
        Slot<MovementState> slot = entry.movement;
        Active<MovementState> active = slot.active;
        if (active == null)
        {
            return;
        }
        if (slot.hasConfirmed)
        {
            boolean restored = false;
            try
            {
                environment.restoreMovementDirect(entry.entityId, slot.confirmed);
                restored = true;
            }
            catch (Throwable failure)
            {
                recordFailure("restore movement", failure);
            }
            if (restored)
            {
                metrics.increment(PreviewMetrics.Counter.RESTORED);
                metrics.increment(PreviewMetrics.Counter.RESTORED_MOVEMENT);
                metrics.increment(reason);
            }
        }
        slot.active = null;
        entry.movementHistory.clear();
    }

    private <T> void restoreFieldActive(int entityId, Slot<T> slot, StreamAction<T> restoreAction,
                                        PreviewMetrics.Counter reason)
    {
        Active<T> active = slot.active;
        if (active == null)
        {
            return;
        }
        if (slot.hasConfirmed)
        {
            boolean restored = false;
            try
            {
                restoreAction.call(entityId, slot.confirmed);
                restored = true;
            }
            catch (Throwable failure)
            {
                recordFailure("restore status field", failure);
            }
            if (restored)
            {
                metrics.increment(PreviewMetrics.Counter.RESTORED);
                metrics.increment(PreviewMetrics.Counter.RESTORED_STATUS);
                metrics.increment(reason);
            }
        }
        slot.active = null;
    }

    private void restoreBlockActive(Entry entry, PreviewMetrics.Counter reason)
    {
        Active<Integer> active = entry.active;
        if (active == null)
        {
            return;
        }
        if (entry.hasConfirmed)
        {
            boolean restored = false;
            try
            {
                environment.restoreBlockDirect(entry.blockPos, entry.confirmedStateId);
                restored = true;
            }
            catch (Throwable failure)
            {
                recordFailure("restore block", failure);
            }
            if (restored)
            {
                metrics.increment(PreviewMetrics.Counter.RESTORED);
                metrics.increment(PreviewMetrics.Counter.RESTORED_BLOCK);
                metrics.increment(reason);
            }
        }
        entry.active = null;
    }

    private void runRollbacks(List<Runnable> rollbacks)
    {
        for (int i = rollbacks.size() - 1; i >= 0; i--)
        {
            try
            {
                rollbacks.get(i).run();
            }
            catch (Throwable failure)
            {
                recordFailure("rollback status", failure);
            }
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
        metrics.increment(PreviewMetrics.Counter.FAILURES);
        if (metrics.get(PreviewMetrics.Counter.FAILURES) <= MAX_LOGGED_FAILURES)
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

    @FunctionalInterface
    private interface StreamAction<T>
    {
        void call(int entityId, T value) throws Throwable;
    }
}
