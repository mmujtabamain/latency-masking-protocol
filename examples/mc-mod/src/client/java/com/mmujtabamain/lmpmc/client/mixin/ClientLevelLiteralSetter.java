package com.mmujtabamain.lmpmc.client.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/** Implemented by the ClientLevel preview mixin: literal block-state apply only (flags 18). */
public interface ClientLevelLiteralSetter
{
    boolean lmp$isPredicting();

    boolean lmp$setLiteralBlock(BlockPos pos, BlockState state);
}
