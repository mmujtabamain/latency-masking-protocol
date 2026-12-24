package com.mmujtabamain.lmpnetplay.mixin;

import com.mmujtabamain.lmpnetplay.server.ServerSide;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla compares a player's state with what viewers have only every few ticks: coverage follows that. */
@Mixin(ServerEntity.class)
public abstract class ServerEntityMixin {
	@Shadow @Final private Entity entity;

	// The first call inside the branch vanilla takes when this tick evaluates position and look.
	@Inject(method = "sendChanges", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;isPassenger()Z"))
	private void lmpnetplay$evaluated(CallbackInfo ci) {
		if (entity instanceof ServerPlayer player) ServerSide.broadcast(player);
	}
}
