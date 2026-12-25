package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.WireFlow;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MinecraftSnapshotFactoryTest
{
    @Test
    void movePlayerSnapshotCopiesFieldsAndLeavesPacketUnchanged()
    {
        ServerboundMovePlayerPacket.PosRot packet = new ServerboundMovePlayerPacket.PosRot(
                1.25, 64.0, -3.5, 90.0F, -15.0F, true, true);
        PacketSnapshot snapshot = MinecraftSnapshotFactory.create(4, 9, WireFlow.SERVERBOUND, packet);

        PacketSnapshot.MovePlayer move = assertInstanceOf(PacketSnapshot.MovePlayer.class, snapshot);
        assertEquals(4, move.connectionId());
        assertEquals(9, move.sequence());
        assertEquals(WireFlow.SERVERBOUND, move.flow());
        assertEquals("minecraft:move_player_pos_rot", move.packetTypeId());
        assertTrue(move.hasPosition());
        assertTrue(move.hasRotation());
        assertEquals(1.25, move.x());
        assertEquals(64.0, move.y());
        assertEquals(-3.5, move.z());
        assertEquals(90.0F, move.yRot());
        assertEquals(-15.0F, move.xRot());
        assertTrue(move.onGround());
        assertTrue(move.horizontalCollision());
        assertEquals(1.25, packet.getX(0.0));
        assertTrue(packet.isOnGround());
    }

    @Test
    void playerActionAndUseItemOnDispatchToTypedSnapshots()
    {
        ServerboundPlayerActionPacket action = new ServerboundPlayerActionPacket(
                ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, new BlockPos(10, 20, 30),
                Direction.NORTH, 7
        );
        PacketSnapshot actionSnapshot = MinecraftSnapshotFactory.create(2, 3, WireFlow.SERVERBOUND, action);
        PacketSnapshot.PlayerAction actionCast = assertInstanceOf(PacketSnapshot.PlayerAction.class, actionSnapshot);
        assertEquals(new BlockPos(10, 20, 30).asLong(), actionCast.blockPos());
        assertEquals(Direction.NORTH.get3DDataValue(), actionCast.directionId());
        assertEquals("START_DESTROY_BLOCK", actionCast.action());
        assertEquals(7, actionCast.actionSequence());

        ServerboundUseItemOnPacket useOn = new ServerboundUseItemOnPacket(
                InteractionHand.OFF_HAND,
                new net.minecraft.world.phys.BlockHitResult(
                        new net.minecraft.world.phys.Vec3(1.5, 2.5, 3.5),
                        Direction.UP, new BlockPos(1, 2, 3), false
                ), 11
        );
        PacketSnapshot.UseItemOn useCast = assertInstanceOf(
                PacketSnapshot.UseItemOn.class,
                MinecraftSnapshotFactory.create(2, 4, WireFlow.SERVERBOUND, useOn)
        );
        assertEquals(1, useCast.handId());
        assertEquals(new BlockPos(1, 2, 3).asLong(), useCast.blockPos());
        assertEquals(Direction.UP.get3DDataValue(), useCast.directionId());
        assertEquals(1.5, useCast.hitX());
        assertEquals(11, useCast.actionSequence());
        assertFalse(useCast.inside());
    }

    @Test
    void playerInputAndGenericFallbackDispatchCorrectly()
    {
        PacketSnapshot.PlayerInput input = assertInstanceOf(
                PacketSnapshot.PlayerInput.class,
                MinecraftSnapshotFactory.create(
                        1, 1, WireFlow.SERVERBOUND,
                        new ServerboundPlayerInputPacket(new Input(true, false, false, false, true, false, true))
                )
        );
        assertTrue(input.forward());
        assertTrue(input.jump());
        assertTrue(input.sprint());
        assertFalse(input.backward());

        // A common serverbound packet with no dedicated snapshot keeps only owned metadata.
        PacketSnapshot fallback = MinecraftSnapshotFactory.create(
                1, 2, WireFlow.SERVERBOUND,
                new net.minecraft.network.protocol.common.ServerboundPongPacket(42)
        );
        assertInstanceOf(PacketSnapshot.Generic.class, fallback);
        assertEquals("minecraft:pong", fallback.packetTypeId());
    }
}
