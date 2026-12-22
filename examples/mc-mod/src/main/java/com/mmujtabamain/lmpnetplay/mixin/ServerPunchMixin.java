package com.mmujtabamain.lmpnetplay.mixin;

import com.mmujtabamain.lmpnetplay.action.Kind;
import com.mmujtabamain.lmpnetplay.server.ServerOperations;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The scope in which vanilla handles a punch, on the server thread. Vanilla itself is unchanged. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerPunchMixin {
	@Shadow public ServerPlayer player;

	@Inject(method = "handlePunch", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;resetLastActionTime()V"))
	private void lmpnetplay$begin(ServerboundPunchPacket packet, CallbackInfo ci) {
		ServerOperations.begin(player, Kind.PUNCH);
	}

	@Inject(method = "handlePunch", at = @At("TAIL"))
	private void lmpnetplay$end(ServerboundPunchPacket packet, CallbackInfo ci) {
		ServerOperations.end(player);
	}
}
