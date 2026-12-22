package com.mmujtabamain.lmpnetplay.client.mixin;

import com.mmujtabamain.lmpnetplay.client.BlockPredictions;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
	@Shadow @Final private BlockStatePredictionHandler blockStatePredictionHandler;

	@Inject(method = "setBlock", at = @At("HEAD"))
	private void lmp$beforeLocal(BlockPos pos, BlockState state, int flags, int depth, CallbackInfoReturnable<Boolean> ci) {
		if (blockStatePredictionHandler.isPredicting()) BlockPredictions.beforeLocal((ClientLevel)(Object)this, pos);
	}

	@Redirect(method = "setBlock", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;retainKnownServerState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/player/LocalPlayer;)V"))
	private void lmp$capture(BlockStatePredictionHandler handler, BlockPos pos, BlockState before, LocalPlayer player) {
		handler.retainKnownServerState(pos, before, player);
		ClientLevel level = (ClientLevel)(Object)this;
		BlockPredictions.capture(level, pos, before, level.getBlockState(pos));
	}

	@Inject(method = "setServerVerifiedBlockState", at = @At("HEAD"))
	private void lmp$verified(BlockPos pos, BlockState state, int flags, CallbackInfo ci) {
		BlockPredictions.verified((ClientLevel)(Object)this, pos);
	}

	@Inject(method = "syncBlockState", at = @At("HEAD"))
	private void lmp$settled(BlockPos pos, BlockState state, net.minecraft.world.phys.Vec3 at, CallbackInfo ci) {
		BlockPredictions.localSettled((ClientLevel)(Object)this, pos);
	}

	@Inject(method = "unload", at = @At("HEAD"))
	private void lmp$unload(LevelChunk chunk, CallbackInfo ci) {
		BlockPredictions.unload((ClientLevel)(Object)this, chunk);
	}
}
