package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.WireFlow;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Type-dispatched snapshot builder. Runs on the hook thread and copies everything needed once
 * into owned primitives/immutable values; the packet itself is never retained.
 */
public final class MinecraftSnapshotFactory
{
    private MinecraftSnapshotFactory() { }

    public static PacketSnapshot create(long connectionId, long sequence, WireFlow flow, Packet<?> packet)
    {
        String typeId = packet.type().id().toString();

        if (packet instanceof ServerboundMovePlayerPacket move)
        {
            return new PacketSnapshot.MovePlayer(connectionId, sequence, flow, typeId,
                move.hasPosition(), move.hasRotation(),
                move.getX(0.0), move.getY(0.0), move.getZ(0.0),
                move.getYRot(0.0F), move.getXRot(0.0F),
                move.isOnGround(), move.horizontalCollision());
        }
        if (packet instanceof ServerboundMoveVehiclePacket move)
        {
            Vec3 position = move.movingTo().position();
            return new PacketSnapshot.MoveVehicle(connectionId, sequence, flow, typeId,
                position.x, position.y, position.z,
                move.movingTo().yRot(), move.movingTo().xRot(), move.onGround());
        }
        if (packet instanceof ServerboundPlayerInputPacket input)
        {
            Input value = input.input();
            return new PacketSnapshot.PlayerInput(connectionId, sequence, flow, typeId,
                value.forward(), value.backward(), value.left(), value.right(),
                value.jump(), value.shift(), value.sprint());
        }
        if (packet instanceof ServerboundUseItemOnPacket useOn)
        {
            BlockHitResult hit = useOn.hitResult();
            Vec3 location = hit.getLocation();
            BlockPos pos = hit.getBlockPos();
            return new PacketSnapshot.UseItemOn(connectionId, sequence, flow, typeId,
                handId(useOn.hand()), pos.asLong(), hit.getDirection().get3DDataValue(),
                location.x, location.y, location.z,
                hit.isInside(), hit.isWorldBorderHit(), useOn.sequence());
        }
        if (packet instanceof ServerboundUseItemPacket useItem)
        {
            return new PacketSnapshot.UseItem(connectionId, sequence, flow, typeId,
                handId(useItem.hand()), useItem.sequence(), useItem.yRot(), useItem.xRot());
        }
        if (packet instanceof ServerboundPlayerActionPacket action)
        {
            return new PacketSnapshot.PlayerAction(connectionId, sequence, flow, typeId,
                action.getPos().asLong(), action.getDirection().get3DDataValue(),
                action.getAction().name(), action.getSequence());
        }
        if (packet instanceof ServerboundInteractPacket interact)
        {
            Vec3 location = interact.location();
            return new PacketSnapshot.Interact(connectionId, sequence, flow, typeId,
                interact.entityId(), handId(interact.hand()),
                location.x, location.y, location.z, interact.usingSecondaryAction());
        }
        if (packet instanceof ServerboundAttackPacket attack)
        {
            return new PacketSnapshot.Attack(connectionId, sequence, flow, typeId, attack.entityId());
        }
        if (packet instanceof ServerboundPlayerCommandPacket command)
        {
            return new PacketSnapshot.PlayerCommand(connectionId, sequence, flow, typeId,
                command.getId(), command.getAction().name(), command.getData());
        }
        if (packet instanceof ServerboundAcceptTeleportationPacket teleport)
        {
            return new PacketSnapshot.AcceptTeleportation(connectionId, sequence, flow, typeId,
                teleport.id(), teleport.x(), teleport.y(), teleport.z(),
                teleport.yRot(), teleport.xRot());
        }
        if (packet instanceof ServerboundCustomPayloadPacket payload)
        {
            return new PacketSnapshot.CustomPayload(connectionId, sequence, flow, typeId,
                payload.payload().type().id().toString());
        }
        return new PacketSnapshot.Generic(connectionId, sequence, flow, typeId);
    }

    private static int handId(InteractionHand hand)
    {
        return hand == InteractionHand.OFF_HAND ? 1 : 0;
    }
}
