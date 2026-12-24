package com.mmujtabamain.lmpnetplay.client.mixin;

import com.mmujtabamain.lmpnetplay.client.BlockGuesses;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
	@Shadow @Final private BlockStatePredictionHandler blockStatePredictionHandler;

	@Inject(method = "setBlock", at = @At("HEAD"))
	private void lmp$changing(BlockPos pos, BlockState state, int flags, int depth, CallbackInfoReturnable<Boolean> ci) {
		BlockGuesses.changing((ClientLevel)(Object)this, pos, blockStatePredictionHandler.isPredicting());
	}

	@Inject(method = "setBlock", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;retainKnownServerState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/player/LocalPlayer;)V"))
	private void lmp$predicted(BlockPos pos, BlockState state, int flags, int depth, CallbackInfoReturnable<Boolean> ci) {
		BlockGuesses.predicted((ClientLevel)(Object)this, pos);
	}

	@ModifyVariable(method = "setServerVerifiedBlockState", at = @At("HEAD"), argsOnly = true)
	private BlockState lmp$verified(BlockState state, BlockPos pos) {
		return BlockGuesses.verified((ClientLevel)(Object)this, pos, state);
	}

	@Inject(method = "syncBlockState", at = @At("HEAD"))
	private void lmp$settled(BlockPos pos, BlockState state, net.minecraft.world.phys.Vec3 at, CallbackInfo ci) {
		BlockGuesses.settled((ClientLevel)(Object)this, pos);
	}

	@Inject(method = "unload", at = @At("HEAD"))
	private void lmp$unload(LevelChunk chunk, CallbackInfo ci) {
		BlockGuesses.replaced((ClientLevel)(Object)this, chunk);
	}
}
