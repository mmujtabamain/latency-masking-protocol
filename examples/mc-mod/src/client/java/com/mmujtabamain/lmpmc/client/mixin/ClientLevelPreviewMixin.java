package com.mmujtabamain.lmpmc.client.mixin;

import com.mmujtabamain.lmpmc.client.ClientLevelLiteralSetter;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Literal preview block apply path. Only the exact block at {@code pos} is changed with
 * {@code UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE} (render update only, no neighbor/shape updates,
 * drops or block-entity side effects). Block-entity states and active vanilla prediction
 * sequences fail closed instead of entering this path.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelPreviewMixin implements ClientLevelLiteralSetter
{
    @Shadow
    @Final
    private BlockStatePredictionHandler blockStatePredictionHandler;

    @Override
    public boolean lmp$isPredicting()
    {
        BlockStatePredictionHandler handler = this.blockStatePredictionHandler;
        return handler != null && handler.isPredicting();
    }

    @Override
    public boolean lmp$setLiteralBlock(BlockPos pos, BlockState state)
    {
        if (pos == null || state == null)
            throw new IllegalArgumentException("null block preview input");
        if (state.hasBlockEntity())
            throw new IllegalStateException("block-entity previews are excluded");
        if (lmp$isPredicting())
            throw new IllegalStateException("preview block apply during active vanilla prediction");
        ClientLevel level = (ClientLevel) (Object) this;
        if (!level.isLoaded(pos))
            throw new IllegalStateException("block preview target chunk is not loaded");
        return level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }
}
