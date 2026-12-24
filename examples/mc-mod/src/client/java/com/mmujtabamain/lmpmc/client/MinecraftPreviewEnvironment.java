package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewElements.Hand;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.StatusState;
import net.minecraft.client.Minecraft;

/**
 * Minecraft client adapter for the pure preview policy. The full direct apply/replace/restore
 * implementation is wired together with the client mixins in the preview-apply step; this
 * skeleton fails closed until then.
 */
final class MinecraftPreviewEnvironment implements PreviewEnvironment
{
    private final Minecraft minecraft;

    MinecraftPreviewEnvironment(Minecraft minecraft)
    {
        this.minecraft = minecraft;
    }

    @Override
    public int localPlayerEntityId()
    {
        return minecraft.player == null ? -1 : minecraft.player.getId();
    }

    @Override
    public boolean isPublisherInCurrentLevel(int publisherId)
    {
        return minecraft.level != null && minecraft.player != null
            && minecraft.level.getEntity(publisherId) != null;
    }

    @Override
    public int resolveRemotePlayerEntity(int publisherId)
    {
        return -1;
    }

    @Override
    public boolean isBlockLoaded(long blockPos)
    {
        return false;
    }

    @Override
    public boolean isValidBlockStateId(int stateId)
    {
        return false;
    }

    @Override
    public boolean isBlockEntityState(int stateId)
    {
        return false;
    }

    @Override
    public boolean isValidEncodedStack(byte[] encodedStack)
    {
        return false;
    }

    @Override
    public MovementState confirmedMovement(int entityId)
    {
        return null;
    }

    @Override
    public StatusState confirmedStatus(int entityId)
    {
        return null;
    }

    @Override
    public int confirmedBlockState(long blockPos)
    {
        return -1;
    }

    @Override
    public void applyMovementDirect(int entityId, MovementState state)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void restoreMovementDirect(int entityId, MovementState confirmedState)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void applyMovementAuthoritativeDirect(int entityId, MovementState authoritativeState)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void applyLivingFlagsDirect(int entityId, int livingFlags)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void restoreLivingFlagsDirect(int entityId, int confirmedLivingFlags)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void applyHandDirect(int entityId, Hand hand, byte[] encodedStack)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void restoreHandDirect(int entityId, Hand hand, byte[] confirmedEncodedStack)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void applyBlockDirect(long blockPos, int stateId)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void restoreBlockDirect(long blockPos, int confirmedStateId)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }

    @Override
    public void applyBlockAuthoritativeDirect(long blockPos, int newStateId)
    {
        throw new IllegalStateException("preview apply not yet wired");
    }
}
