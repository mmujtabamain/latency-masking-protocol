package com.mmujtabamain.lmpnetplay.mixin;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.common.ServerCommonPacketListener;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * An LMP record names the packet right after it, so both must be handled in the order sent.
 * Fabric runs payloads as server tasks, vanilla runs packets from its own queue: LMP's go there too.
 */
@Mixin(ServerboundCustomPayloadPacket.class)
public abstract class ServerboundPayloadMixin {
	@Inject(method = "handle(Lnet/minecraft/network/protocol/common/ServerCommonPacketListener;)V", at = @At("HEAD"))
	private void lmpnetplay$inOrder(ServerCommonPacketListener listener, CallbackInfo ci) {
		ServerboundCustomPayloadPacket self = (ServerboundCustomPayloadPacket) (Object) this;
		if (listener instanceof ServerGamePacketListenerImpl game && self.payload().type().id().getNamespace().equals(LmpNetplay.MOD_ID))
			PacketUtils.ensureRunningOnSameThread(self, game, game.player.level().getServer().packetProcessor());
	}
}
