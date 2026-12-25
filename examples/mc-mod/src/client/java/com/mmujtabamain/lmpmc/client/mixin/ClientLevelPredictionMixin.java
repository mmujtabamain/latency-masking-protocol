package com.mmujtabamain.lmpmc.client.mixin;

import com.mmujtabamain.lmpmc.client.ClientCapture;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Read-only client prediction observer. It only records the first outermost predicted {@code ClientLevel.setBlock} per
 * {@code BlockStatePredictionHandler} sequence after vanilla has written it, and clears/acknowledges the same sequence
 * when vanilla receives {@code ClientboundBlockChangedAckPacket}. It never cancels, mutates or delays the vanilla
 * write, prediction handler, neighbor/shape updates or secondary blocks.
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelPredictionMixin
{
    @Shadow
    @Final
    private BlockStatePredictionHandler blockStatePredictionHandler;

    @Unique
    private int lmp$setBlockDepth;

    @Unique
    private boolean lmp$outerPredicting;

    @Unique
    private long lmp$outerBlockPos;

    @Unique
    private int lmp$outerSequence;

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("HEAD")
    )
    private void lmp$beforeSetBlock(BlockPos pos, BlockState state, int flags, int recursionLeft,
                                    CallbackInfoReturnable<Boolean> cir)
    {
        try
        {
            int depth = this.lmp$setBlockDepth;
            this.lmp$setBlockDepth = depth + 1;
            if (depth != 0) return;
            BlockStatePredictionHandler handler = this.blockStatePredictionHandler;
            if (handler != null && handler.isPredicting())
            {
                this.lmp$outerPredicting = true;
                this.lmp$outerBlockPos = pos.asLong();
                this.lmp$outerSequence = handler.currentSequence();
            }
            else
            {
                this.lmp$outerPredicting = false;
            }
        }
        catch (Throwable ignored)
        {
            this.lmp$outerPredicting = false;
        }
    }

    @Inject(
            method = "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
            at = @At("RETURN")
    )
    private void lmp$afterSetBlock(BlockPos pos, BlockState state, int flags, int recursionLeft,
                                   CallbackInfoReturnable<Boolean> cir)
    {
        try
        {
            int depth = this.lmp$setBlockDepth - 1;
            if (depth < 0) depth = 0;
            this.lmp$setBlockDepth = depth;
            if (depth != 0 || !this.lmp$outerPredicting) return;
            this.lmp$outerPredicting = false;
            if (!cir.getReturnValueZ()) return;

            ClientLevel level = (ClientLevel) (Object) this;
            BlockPos changedPos = BlockPos.of(this.lmp$outerBlockPos);
            BlockState changedState = level.getBlockState(changedPos);
            ClientCapture.onPredictedBlock(
                    level, this.lmp$outerSequence, changedPos.asLong(),
                    Block.getId(changedState), changedState.hasBlockEntity()
            );
        }
        catch (Throwable ignored)
        {
            // Observation must never disturb vanilla block updates.
        }
    }

    @Inject(method = "handleBlockChangedAck(I)V", at = @At("HEAD"))
    private void lmp$beforeBlockChangedAck(int sequence, CallbackInfo ci)
    {
        try
        {
            ClientCapture.onBlockChangedAck(sequence);
        }
        catch (Throwable ignored)
        {
            // Observation must never disturb vanilla acknowledgement handling.
        }
    }
}
