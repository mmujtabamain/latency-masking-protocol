package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewElements.Hand;
import com.mmujtabamain.lmpmc.preview.PreviewElements.MovementElement;
import com.mmujtabamain.lmpmc.preview.PreviewElements.StatusElement;

import java.util.Objects;

/**
 * Narrow Minecraft-facing adapter used by the pure preview policy state machine.
 *
 * <p>Every method is called on the client owner thread. Implementations for Minecraft will use
 * vanilla direct setters/snap helpers only; there is deliberately no interpolation/smoothing operation in this
 * interface.
 */
public interface PreviewEnvironment
{
    int localPlayerEntityId();

    boolean isPublisherInCurrentLevel(int publisherId);

    /** Returns the remote player entity id for the publisher, or -1 when not spawned/mapped. */
    int resolveRemotePlayerEntity(int publisherId);

    boolean isBlockLoaded(long blockPos);

    boolean isValidBlockStateId(int stateId);

    boolean isBlockEntityState(int stateId);

    /** Adapter-side stack decode validation (registry-aware ItemStack optional codec). */
    boolean isValidEncodedStack(byte[] encodedStack);

    /** Read the current confirmed vanilla movement pose/flags for a remote player entity. */
    MovementState confirmedMovement(int entityId);

    /** Read the current confirmed living flags and bounded main/off-hand stacks. */
    StatusState confirmedStatus(int entityId);

    /** Read the current confirmed block state id at a loaded position, or -1 if unavailable. */
    int confirmedBlockState(long blockPos);

    // Direct movement application/replacement/restoration: no interpolation path for
    // authoritative/restore states. Preview application uses vanilla's own smooth remote-player
    // interpolation path so walking animation and tick-to-render interpolation stay natural.
    void applySneaking(int entityId, boolean sneaking);

    void swing(int entityId, com.mmujtabamain.lmpmc.capture.CaptureObservation.Action action);

    void applyMovementDirect(int entityId, MovementState state);

    /** Applies only previewed pose/shared flags/on-ground state, leaving position interpolation. */
    void applyMovementPoseDirect(int entityId, MovementState state);

    void restoreMovementDirect(int entityId, MovementState confirmedState);

    void applyMovementAuthoritativeDirect(int entityId, MovementState authoritativeState);

    // Direct status application/restoration via the same vanilla setters as authoritative data.
    void applyLivingFlagsDirect(int entityId, int livingFlags);

    void restoreLivingFlagsDirect(int entityId, int confirmedLivingFlags);

    void applyHandDirect(int entityId, Hand hand, byte[] encodedStack);

    void restoreHandDirect(int entityId, Hand hand, byte[] confirmedEncodedStack);

    // Direct literal block-state application/restoration.
    void applyBlockDirect(long blockPos, int stateId);

    void restoreBlockDirect(long blockPos, int confirmedStateId);

    record MovementState(double x, double y, double z, float yRot, float xRot, float headYaw,
                         int flags)
    {
        public MovementState
        {
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            requireFinite(yRot, "yRot");
            requireFinite(xRot, "xRot");
            requireFinite(headYaw, "headYaw");
            if ((flags & ~MovementElement.FLAG_MASK) != 0)
            {
                throw new IllegalArgumentException(
                        "movement flags contain reserved bits: " + Integer.toHexString(flags));
            }
        }

        public static MovementState from(MovementElement element)
        {
            Objects.requireNonNull(element, "element");
            return new MovementState(
                    element.x(), element.y(), element.z(), element.yRot(),
                    element.xRot(), element.headYaw(), element.flags()
            );
        }

        public MovementElement toElement()
        {
            return new MovementElement(x, y, z, yRot, xRot, headYaw, flags);
        }

        public boolean onGround()
        {
            return (flags & MovementElement.FLAG_ON_GROUND) != 0;
        }
    }

    record StatusState(int livingFlags, EncodedStack mainHand, EncodedStack offHand)
    {
        public StatusState
        {
            if (livingFlags < 0
                || (livingFlags & ~StatusElement.LIVING_FLAG_MASK) != 0)
            {
                throw new IllegalArgumentException(
                        "living flags contain reserved bits: " + Integer.toHexString(livingFlags));
            }
        }

        public EncodedStack hand(Hand hand)
        {
            return hand == Hand.MAIN_HAND ? mainHand : offHand;
        }
    }

    /**
     * Partial/absolute authoritative movement update. The Minecraft adapter computes absolute endpoint values and sets
     * the corresponding present flags.
     */
    record AuthoritativeMovement(boolean hasPosition, double x, double y, double z,
                                 boolean hasRotation, float yRot, float xRot, boolean hasHeadYaw, float headYaw,
                                 boolean hasOnGround, boolean onGround, boolean hasFlags, int flags)
    {
        public AuthoritativeMovement
        {
            if (hasPosition)
            {
                requireFinite(x, "x");
                requireFinite(y, "y");
                requireFinite(z, "z");
            }
            if (hasRotation)
            {
                requireFinite(yRot, "yRot");
                requireFinite(xRot, "xRot");
            }
            if (hasHeadYaw)
            {
                requireFinite(headYaw, "headYaw");
            }
            if (hasFlags && (flags & ~MovementElement.FLAG_MASK) != 0)
            {
                throw new IllegalArgumentException(
                        "movement flags contain reserved bits: " + Integer.toHexString(flags));
            }
        }

        public MovementState applyTo(MovementState base)
        {
            Objects.requireNonNull(base, "base");
            double nx = hasPosition ? x : base.x();
            double ny = hasPosition ? y : base.y();
            double nz = hasPosition ? z : base.z();
            float nyRot = hasRotation ? yRot : base.yRot();
            float nxRot = hasRotation ? xRot : base.xRot();
            float nHeadYaw = hasHeadYaw ? headYaw : base.headYaw();
            int nFlags = hasFlags ? flags : base.flags();
            if (hasOnGround)
            {
                nFlags = onGround
                         ? (nFlags | MovementElement.FLAG_ON_GROUND)
                         : (nFlags & ~MovementElement.FLAG_ON_GROUND);
            }
            return new MovementState(nx, ny, nz, nyRot, nxRot, nHeadYaw, nFlags);
        }
    }

    private static void requireFinite(double value, String name)
    {
        if (!Double.isFinite(value))
        {
            throw new IllegalArgumentException(name + " is not finite: " + value);
        }
    }

    private static void requireFinite(float value, String name)
    {
        if (!Float.isFinite(value))
        {
            throw new IllegalArgumentException(name + " is not finite: " + value);
        }
    }
}
