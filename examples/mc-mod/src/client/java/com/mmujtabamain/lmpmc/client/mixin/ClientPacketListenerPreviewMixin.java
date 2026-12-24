package com.mmujtabamain.lmpmc.client.mixin;

import com.mmujtabamain.lmpmc.client.ClientPreviewHooks;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Client-thread preview settlement/replacement hooks. Movement-family packets run before vanilla
 * interpolation and are cancelled only when an active preview was directly replaced; block,
 * entity-data, equipment, removal, respawn and chunk-unload hooks record authoritative state and
 * release previews without altering vanilla's normal handling.
 */
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerPreviewMixin
{
    @Inject(method = "handleMoveEntity(Lnet/minecraft/network/protocol/game/ClientboundMoveEntityPacket;)V",
        at = @At("HEAD"), cancellable = true)
    private void lmp$previewMoveEntity(ClientboundMoveEntityPacket packet, CallbackInfo ci)
    {
        try
        {
            if (ClientPreviewHooks.onMoveEntity((ClientPacketListener) (Object) this, packet))
                ci.cancel();
        }
        catch (Throwable ignored)
        {
            // Preview handling must never escape into vanilla packet handling.
        }
    }

    @Inject(method = "handleEntityPositionSync(Lnet/minecraft/network/protocol/game/ClientboundEntityPositionSyncPacket;)V",
        at = @At("HEAD"), cancellable = true)
    private void lmp$previewEntityPositionSync(ClientboundEntityPositionSyncPacket packet,
        CallbackInfo ci)
    {
        try
        {
            if (ClientPreviewHooks.onEntityPositionSync((ClientPacketListener) (Object) this, packet))
                ci.cancel();
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleTeleportEntity(Lnet/minecraft/network/protocol/game/ClientboundTeleportEntityPacket;)V",
        at = @At("HEAD"), cancellable = true)
    private void lmp$previewTeleportEntity(ClientboundTeleportEntityPacket packet, CallbackInfo ci)
    {
        try
        {
            if (ClientPreviewHooks.onTeleportEntity((ClientPacketListener) (Object) this, packet))
                ci.cancel();
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleRotateMob(Lnet/minecraft/network/protocol/game/ClientboundRotateHeadPacket;)V",
        at = @At("HEAD"), cancellable = true)
    private void lmp$previewRotateHead(ClientboundRotateHeadPacket packet, CallbackInfo ci)
    {
        try
        {
            if (ClientPreviewHooks.onRotateHead((ClientPacketListener) (Object) this, packet))
                ci.cancel();
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleMoveVehicle(Lnet/minecraft/network/protocol/game/ClientboundMoveVehiclePacket;)V",
        at = @At("HEAD"), cancellable = true)
    private void lmp$previewMoveVehicle(ClientboundMoveVehiclePacket packet, CallbackInfo ci)
    {
        try
        {
            if (ClientPreviewHooks.onMoveVehicle((ClientPacketListener) (Object) this, packet))
                ci.cancel();
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleBlockUpdate(Lnet/minecraft/network/protocol/game/ClientboundBlockUpdatePacket;)V",
        at = @At("HEAD"))
    private void lmp$previewBlockUpdate(ClientboundBlockUpdatePacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onBlockUpdate((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleChunkBlocksUpdate(Lnet/minecraft/network/protocol/game/ClientboundSectionBlocksUpdatePacket;)V",
        at = @At("HEAD"))
    private void lmp$previewSectionBlocks(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onSectionBlocksUpdate((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleSetEntityData(Lnet/minecraft/network/protocol/game/ClientboundSetEntityDataPacket;)V",
        at = @At("HEAD"))
    private void lmp$previewSetEntityData(ClientboundSetEntityDataPacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onSetEntityData((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleSetEntityData(Lnet/minecraft/network/protocol/game/ClientboundSetEntityDataPacket;)V",
        at = @At("TAIL"))
    private void lmp$previewSetEntityDataTail(ClientboundSetEntityDataPacket packet,
        CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onSetEntityDataTail((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleSetEquipment(Lnet/minecraft/network/protocol/game/ClientboundSetEquipmentPacket;)V",
        at = @At("HEAD"))
    private void lmp$previewSetEquipment(ClientboundSetEquipmentPacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onSetEquipment((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleAddEntity(Lnet/minecraft/network/protocol/game/ClientboundAddEntityPacket;)V",
        at = @At("HEAD"))
    private void lmp$previewAddEntity(ClientboundAddEntityPacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onAddEntity((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleRemoveEntities(Lnet/minecraft/network/protocol/game/ClientboundRemoveEntitiesPacket;)V",
        at = @At("HEAD"))
    private void lmp$previewRemoveEntities(ClientboundRemoveEntitiesPacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onRemoveEntities((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleRespawn(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
        at = @At("HEAD"))
    private void lmp$previewRespawn(ClientboundRespawnPacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onRespawn((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }

    @Inject(method = "handleForgetLevelChunk(Lnet/minecraft/network/protocol/game/ClientboundForgetLevelChunkPacket;)V",
        at = @At("HEAD"))
    private void lmp$previewForgetChunk(ClientboundForgetLevelChunkPacket packet, CallbackInfo ci)
    {
        try
        {
            ClientPreviewHooks.onForgetLevelChunk((ClientPacketListener) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
        }
    }
}
