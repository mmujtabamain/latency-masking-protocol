package com.mmujtabamain.lmpnetplay.mixin;

import com.mmujtabamain.lmpnetplay.net.ClientboundHook;
import com.mmujtabamain.lmpnetplay.server.ServerOperations;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The one place through which vanilla runs every packet on its game thread, on both sides. The
 * hidden server's own actions and early events do not pass here: they are handled directly.
 */
@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
public abstract class PacketProcessorMixin {
	@Shadow @Final private PacketListener listener;
	@Shadow @Final private Packet<?> packet;

	@Inject(method = "handle", cancellable = true, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/network/protocol/Packet;handle(Lnet/minecraft/network/PacketListener;)V"))
	private void lmpnetplay$handling(CallbackInfo ci) {
		if (listener instanceof ServerGamePacketListenerImpl game) ServerOperations.handling(game.player, packet);
		else if (listener.flow() == PacketFlow.CLIENTBOUND && ClientboundHook.skip.test(packet)) ci.cancel();
	}
}
