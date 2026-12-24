package com.mmujtabamain.lmpnetplay.client.mixin;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.client.ClientSide;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe the ordered play stream after vanilla queues each packet. Never mirror private payloads. */
@Mixin(Connection.class)
public abstract class ConnectionMixin {
	@Inject(method = "sendPacket", at = @At("HEAD"))
	private void lmp$sending(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
		ClientSide.packetSending((Connection)(Object)this, packet);
	}

	@Inject(method = "sendPacket", at = @At("RETURN"))
	private void lmp$sent(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
		if (packet instanceof ServerboundCustomPayloadPacket custom &&
			custom.payload().type().id().getNamespace().equals(LmpNetplay.MOD_ID)) return;
		ClientSide.packetSent((Connection)(Object)this);
	}
}
