package com.mmujtabamain.lmpnetplay.client.mixin;

import com.mmujtabamain.lmpnetplay.client.ClientSide;
import com.mmujtabamain.lmpnetplay.client.Prediction;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionPath;
import org.spongepowered.asm.mixin.injection.Redirect;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.component.SwingAnimation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
	// Run after Minecraft dispatches the packet onto the game thread.
	@Inject(method = "handleSwingAnimation", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;getEntity(I)Lnet/minecraft/world/entity/Entity;"), cancellable = true)
	private void lmpnetplay$skipShownSwing(ClientboundSwingAnimationPacket packet, CallbackInfo ci) {
		if (packet.hand() == InteractionHand.MAIN_HAND && SwingAnimation.DEFAULT.equals(packet.animation())
			&& ClientSide.consumeSwingEcho(packet.entityId())) ci.cancel();
	}

	@Redirect(method = {"handleMoveEntity", "handleEntityPositionSync"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;moveOrInterpolateTo(Lnet/minecraft/world/entity/PositionPath;FF)V"))
	private void lmpnetplay$moveOrInterpolateTo(Entity entity, PositionPath path, float yaw, float pitch) {
		if (!Prediction.defer(entity, path.endPosition(), yaw, pitch, null)) entity.moveOrInterpolateTo(path, yaw, pitch);
	}

	@Redirect(method = "handleMoveEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;moveOrInterpolateTo(Lnet/minecraft/world/entity/PositionPath;)V"))
	private void lmpnetplay$moveOrInterpolateTo(Entity entity, PositionPath path) {
		if (!Prediction.defer(entity, path.endPosition(), null, null, null)) entity.moveOrInterpolateTo(path);
	}

	@Redirect(method = "handleMoveEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;moveOrInterpolateTo(FF)V"))
	private void lmpnetplay$moveOrInterpolateTo(Entity entity, float yaw, float pitch) {
		if (!Prediction.defer(entity, null, yaw, pitch, null)) entity.moveOrInterpolateTo(yaw, pitch);
	}

	@Redirect(method = {"handleRotateMob", "handleEntityPositionSync"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/entity/Entity;lerpHeadTo(F)V"))
	private void lmpnetplay$lerpHeadTo(Entity entity, float head) {
		if (!Prediction.defer(entity, null, null, null, head)) entity.lerpHeadTo(head);
	}

	@Inject(method = "handleSetEntityData", at = @At("TAIL"))
	private void lmpnetplay$flags(ClientboundSetEntityDataPacket packet, CallbackInfo ci) {
		// Entity's shared flags are the first synchronized data field.
		if (packet.packedItems().stream().anyMatch(item -> item.id() == 0))
			Prediction.flags(Minecraft.getInstance().level.getEntity(packet.id()));
	}

	@Inject(method = "handleTeleportEntity", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/multiplayer/ClientLevel;getEntity(I)Lnet/minecraft/world/entity/Entity;"))
	private void lmpnetplay$teleport(ClientboundTeleportEntityPacket packet, CallbackInfo ci) {
		Prediction.teleport(Minecraft.getInstance().level.getEntity(packet.id()));
	}
}
