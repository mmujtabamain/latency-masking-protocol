package com.mmujtabamain.lmpnetplay.client.mixin;

import com.mmujtabamain.lmpnetplay.client.ClientSide;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A vanilla position update is older than a direct preview above coverage: after vanilla
 * retargets a player, the newer preview is applied again (spec 9.6, receiver display rule).
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
	@Inject(method = {"handleMoveEntity", "handleEntityPositionSync", "handleTeleportEntity", "handleRotateMob"}, at = @At("TAIL"))
	private void lmpnetplay$keepNewerPreview(CallbackInfo ci) {
		ClientSide.applyAll(Minecraft.getInstance());
	}
}
