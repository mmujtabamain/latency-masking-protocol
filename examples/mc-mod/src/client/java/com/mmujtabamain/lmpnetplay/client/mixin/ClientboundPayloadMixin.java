package com.mmujtabamain.lmpnetplay.client.mixin;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.common.ClientCommonPacketListener;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A decision goes right before its results: keep that order here too (see ServerboundPayloadMixin). */
@Mixin(ClientboundCustomPayloadPacket.class)
public abstract class ClientboundPayloadMixin {
	@Inject(method = "handle(Lnet/minecraft/network/protocol/common/ClientCommonPacketListener;)V", at = @At("HEAD"))
	private void lmpnetplay$inOrder(ClientCommonPacketListener listener, CallbackInfo ci) {
		ClientboundCustomPayloadPacket self = (ClientboundCustomPayloadPacket) (Object) this;
		if (listener instanceof ClientPacketListener game && self.payload().type().id().getNamespace().equals(LmpNetplay.MOD_ID))
			PacketUtils.ensureRunningOnSameThread(self, game, Minecraft.getInstance().packetProcessor());
	}
}
