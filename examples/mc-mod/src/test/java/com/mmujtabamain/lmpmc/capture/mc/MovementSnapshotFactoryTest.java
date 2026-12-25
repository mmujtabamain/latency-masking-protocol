package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.PlayerIdentity;
import com.mmujtabamain.lmpmc.capture.WireFlow;
import com.mmujtabamain.lmpmc.lmp.LmpSeqPayload;
import com.mojang.datafixers.util.Pair;
import io.netty.buffer.Unpooled;
import net.minecraft.core.Holder;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class MovementSnapshotFactoryTest
{
    private static final PlayerIdentity PLAYER = new PlayerIdentity(77L, "uuid-77");

    @BeforeAll
    static void bootstrap()
    {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        // Unit tests do not start a server's datapack/component reload; bind the stone item's
        // default component map so ItemStack construction behaves like in-game.
        BuiltInRegistries.ITEM.get(BuiltInRegistries.ITEM.getKey(Items.STONE))
                              .orElseThrow().bindComponents(net.minecraft.core.component.DataComponentMap.EMPTY);
    }

    @Test
    void setCarriedItemSnapshotCopiesSlot()
    {
        PacketSnapshot.SetCarriedItem snapshot = assertInstanceOf(
                PacketSnapshot.SetCarriedItem.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 3, 4, WireFlow.SERVERBOUND,
                        new ServerboundSetCarriedItemPacket(7)
                )
        );
        assertEquals(7, snapshot.slot());
        assertEquals(PLAYER, snapshot.playerIdentity());
        assertEquals(3, snapshot.connectionId());
        assertEquals(4, snapshot.sequence());
    }

    @Test
    void entityPositionSyncCopiesEndPositionRotationPathAndNoPositionPathReference()
    {
        PositionPath linear = PositionPath.of(new Vec3(1.25, 64.0, -2.5));
        PacketSnapshot.EntityPositionSync linearSnapshot =
                assertInstanceOf(
                        PacketSnapshot.EntityPositionSync.class,
                        MinecraftSnapshotFactory.create(
                                PLAYER, 5, 1, WireFlow.CLIENTBOUND,
                                new ClientboundEntityPositionSyncPacket(
                                        21, linear, 90.0F, -15.0F, 45.0F,
                                        true
                                )
                        )
                );
        assertEquals(21, linearSnapshot.entityId());
        assertEquals(1.25, linearSnapshot.x());
        assertEquals(64.0, linearSnapshot.y());
        assertEquals(-2.5, linearSnapshot.z());
        assertEquals(90.0F, linearSnapshot.yRot());
        assertEquals(-15.0F, linearSnapshot.xRot());
        assertEquals(45.0F, linearSnapshot.yHeadRot());
        assertTrue(linearSnapshot.onGround());
        assertEquals(0, linearSnapshot.stepCount());
        assertEquals("LINEAR", linearSnapshot.pathType());

        PositionPath stepped = PositionPath.stepped(
                List.of(new PositionStep(new Vec3(1, 2, 3), 0), new PositionStep(new Vec3(4, 5, 6), 2)),
                true
        );
        PacketSnapshot.EntityPositionSync steppedSnapshot =
                assertInstanceOf(
                        PacketSnapshot.EntityPositionSync.class,
                        MinecraftSnapshotFactory.create(
                                PLAYER, 5, 2, WireFlow.CLIENTBOUND,
                                new ClientboundEntityPositionSyncPacket(
                                        22, stepped, 10.0F, 20.0F, 30.0F,
                                        false
                                )
                        )
                );
        assertEquals(22, steppedSnapshot.entityId());
        assertEquals(4.0, steppedSnapshot.x());
        assertEquals(5.0, steppedSnapshot.y());
        assertEquals(6.0, steppedSnapshot.z());
        assertEquals(2, steppedSnapshot.stepCount());
        assertEquals("STEPPED", steppedSnapshot.pathType());
        assertFalse(steppedSnapshot.onGround());
    }

    @Test
    void moveEntityPacketsCopyDeltaBytesAndDegreesWithoutRetainingDelta()
    {
        PacketSnapshot.MoveEntity pos = assertInstanceOf(
                PacketSnapshot.MoveEntity.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 6, 1, WireFlow.CLIENTBOUND,
                        new ClientboundMoveEntityPacket.Pos(
                                33, new VecDelta.Linear(
                                (short) 1, (short) -2,
                                (short) 3
                        ), true
                        )
                )
        );
        assertEquals(33, pos.entityId());
        assertTrue(pos.hasPosition());
        assertFalse(pos.hasRotation());
        assertTrue(pos.onGround());
        assertEquals(0, pos.stepCount());
        assertTrue(pos.hasDeltaX());
        assertTrue(pos.hasDeltaZ());
        assertFalse(pos.deltaTruncated());
        assertEquals(6, pos.deltaBytes().length());
        assertEquals(0.0F, pos.yRot());
        assertEquals(0.0F, pos.xRot());

        PacketSnapshot.MoveEntity rot = assertInstanceOf(
                PacketSnapshot.MoveEntity.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 6, 2, WireFlow.CLIENTBOUND,
                        new ClientboundMoveEntityPacket.Rot(34, (byte) 64, (byte) -32, false)
                )
        );
        assertEquals(34, rot.entityId());
        assertFalse(rot.hasPosition());
        assertTrue(rot.hasRotation());
        assertEquals(90.0F, rot.yRot());
        assertEquals(-45.0F, rot.xRot());
        assertFalse(rot.onGround());

        VecDelta stepped = new VecDelta.Stepped(
                List.of(
                        new VecDelta.Stepped.DeltaStep((short) 1, (short) 2, (short) 3, 4)), true
        );
        PacketSnapshot.MoveEntity posRot = assertInstanceOf(
                PacketSnapshot.MoveEntity.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 6, 3, WireFlow.CLIENTBOUND,
                        new ClientboundMoveEntityPacket.PosRot(
                                35, stepped, (byte) 10, (byte) 20,
                                true
                        )
                )
        );
        assertEquals(35, posRot.entityId());
        assertEquals(1, posRot.stepCount());
        assertTrue(posRot.hasDeltaX());
        assertTrue(posRot.hasDeltaZ());
        assertTrue(posRot.hasPosition());
        assertTrue(posRot.hasRotation());

        // Decoding the copied delta bytes reconstructs the relative endpoint.
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(posRot.deltaBytes().copy()));
        try
        {
            VecDelta decoded = VecDelta.read(buf, posRot.stepCount());
            assertEquals(stepped, decoded);
        }
        finally
        {
            buf.release();
        }
    }

    @Test
    void teleportRotateHeadAndMoveVehicleSnapshotsCopyPrimitives()
    {
        PositionMoveRotation change = new PositionMoveRotation(
                new Vec3(1, 2, 3),
                new Vec3(0.1, 0.2, 0.3), 45.0F, -30.0F
        );
        Set<Relative> relatives = Set.of(Relative.X, Relative.Y_ROT);
        PacketSnapshot.TeleportEntity teleport = assertInstanceOf(
                PacketSnapshot.TeleportEntity.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 7, 1, WireFlow.CLIENTBOUND,
                        new ClientboundTeleportEntityPacket(44, change, relatives, true)
                )
        );
        assertEquals(44, teleport.entityId());
        assertEquals(1.0, teleport.x());
        assertEquals(2.0, teleport.y());
        assertEquals(3.0, teleport.z());
        assertEquals(0.1, teleport.deltaX());
        assertEquals(0.2, teleport.deltaY());
        assertEquals(0.3, teleport.deltaZ());
        assertEquals(45.0F, teleport.yRot());
        assertEquals(-30.0F, teleport.xRot());
        assertEquals(Relative.pack(relatives), teleport.relativesMask());
        assertTrue(teleport.onGround());

        FriendlyByteBuf headBuf = new FriendlyByteBuf(Unpooled.buffer());
        ClientboundRotateHeadPacket headPacket;
        try
        {
            headBuf.writeVarInt(45);
            headBuf.writeByte((byte) 64);
            headPacket = ClientboundRotateHeadPacket.STREAM_CODEC.decode(headBuf);
        }
        finally
        {
            headBuf.release();
        }
        PacketSnapshot.RotateHead head = assertInstanceOf(
                PacketSnapshot.RotateHead.class,
                MinecraftSnapshotFactory.create(PLAYER, 7, 2, WireFlow.CLIENTBOUND, headPacket)
        );
        assertEquals(45, head.entityId());
        assertEquals(90.0F, head.yHeadRot());

        PacketSnapshot.MoveVehicle vehicle = assertInstanceOf(
                PacketSnapshot.MoveVehicle.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 7, 3, WireFlow.CLIENTBOUND,
                        new ClientboundMoveVehiclePacket(PositionAndRotation.of(
                                new Vec3(4, 5, 6), 30.0F,
                                -10.0F
                        ))
                )
        );
        assertEquals(PacketSnapshot.MoveVehicle.UNKNOWN_ENTITY_ID, vehicle.entityId());
        assertEquals(4.0, vehicle.x());
        assertEquals(5.0, vehicle.y());
        assertEquals(6.0, vehicle.z());
        assertEquals(30.0F, vehicle.yRot());
        assertEquals(-10.0F, vehicle.xRot());
        assertFalse(vehicle.onGround());
    }

    @Test
    void setEntityDataExtractsOnlyFlagsPoseAndLivingFlags()
    {
        List<SynchedEntityData.DataValue<?>> values = List.of(
                new SynchedEntityData.DataValue<>(0, EntityDataSerializers.BYTE, (byte) 0x40),
                new SynchedEntityData.DataValue<>(6, EntityDataSerializers.POSE, Pose.CROUCHING),
                new SynchedEntityData.DataValue<>(8, EntityDataSerializers.BYTE, (byte) 0x02),
                // Unsupported ids must be ignored and never retained.
                new SynchedEntityData.DataValue<>(10, EntityDataSerializers.BYTE, (byte) 1)
        );
        PacketSnapshot.SetEntityData data = assertInstanceOf(
                PacketSnapshot.SetEntityData.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 8, 1, WireFlow.CLIENTBOUND,
                        new ClientboundSetEntityDataPacket(55, values)
                )
        );
        assertEquals(55, data.entityId());
        assertTrue(data.hasSharedFlags());
        assertEquals((byte) 0x40, data.sharedFlags());
        assertTrue(data.hasPose());
        assertEquals(Pose.CROUCHING.id(), data.poseId());
        assertTrue(data.hasLivingFlags());
        assertEquals((byte) 0x02, data.livingFlags());

        PacketSnapshot.SetEntityData empty = assertInstanceOf(
                PacketSnapshot.SetEntityData.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 8, 2, WireFlow.CLIENTBOUND,
                        new ClientboundSetEntityDataPacket(56, List.of())
                )
        );
        assertFalse(empty.hasSharedFlags());
        assertFalse(empty.hasPose());
        assertFalse(empty.hasLivingFlags());
    }

    @Test
    void setEquipmentKeepsOnlyHandsWithBoundedStackBytesAndTruncationFlag()
    {
        ItemStack main = new ItemStack(Items.STONE);
        ItemStack off = new ItemStack(Items.STONE, 2);
        ItemStack oversized = new ItemStack(Items.STONE);
        oversized.set(
                net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("x".repeat(120))
        );
        PacketSnapshot.SetEquipment equipment = assertInstanceOf(
                PacketSnapshot.SetEquipment.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 9, 1, WireFlow.CLIENTBOUND,
                        new ClientboundSetEquipmentPacket(
                                66, List.of(
                                Pair.of(EquipmentSlot.MAINHAND, main),
                                Pair.of(EquipmentSlot.OFFHAND, oversized),
                                Pair.of(EquipmentSlot.HEAD, off)
                        )
                        )
                )
        );
        assertEquals(66, equipment.entityId());
        assertEquals(2, equipment.updates().size());
        var mainUpdate = equipment.updates().get(0);
        assertEquals(EquipmentSlot.MAINHAND.getId(), mainUpdate.slotId());
        assertEquals(EquipmentSlot.MAINHAND.getName(), mainUpdate.slotName());
        assertEquals(BuiltInRegistries.ITEM.getId(Items.STONE), mainUpdate.itemId());
        assertEquals(1, mainUpdate.count());
        assertFalse(mainUpdate.stackTruncated());
        assertTrue(mainUpdate.encodedStack().length() > 0
                   && mainUpdate.encodedStack().length() <= 60);

        var offUpdate = equipment.updates().get(1);
        assertEquals(EquipmentSlot.OFFHAND.getId(), offUpdate.slotId());
        assertEquals(BuiltInRegistries.ITEM.getId(Items.STONE), offUpdate.itemId());
        assertEquals(1, offUpdate.count());
        assertTrue(offUpdate.stackTruncated());
        assertEquals(60, offUpdate.encodedStack().length());
    }

    @Test
    void handStackEncodingOmitsOversizedStacksAndKeepsEmptyStacks()
    {
        OwnedBytes empty = ItemStackSnapshots.encodeForHandOrOmit(ItemStack.EMPTY);
        assertEquals(1, empty.length());
        assertEquals(0, empty.byteAt(0));

        ItemStack normal = new ItemStack(Items.STONE);
        OwnedBytes normalBytes = ItemStackSnapshots.encodeForHandOrOmit(normal);
        assertTrue(normalBytes.length() >= 2 && normalBytes.length() <= 60);

        ItemStack oversized = new ItemStack(Items.STONE);
        oversized.set(
                net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("y".repeat(120))
        );
        OwnedBytes omitted = ItemStackSnapshots.encodeForHandOrOmit(oversized);
        assertTrue(omitted.isEmpty());
        assertTrue(ItemStackSnapshots.encode(oversized, ItemStackSnapshots.MAX_HAND_STACK_BYTES)
                                     .truncated());
    }

    @Test
    void addRemoveRespawnAndPlayerInfoSnapshotsCopyLifecycleIdentity()
    {
        UUID uuid = UUID.fromString("12345678-1234-5678-90ab-cdef01234567");
        ClientboundAddEntityPacket addPacket = new ClientboundAddEntityPacket(
                88, uuid, 1.5, 64.0,
                -2.5, 15.0F, 30.0F, EntityTypes.PLAYER, 0, Vec3.ZERO, 45.0
        );
        PacketSnapshot.AddEntity add = assertInstanceOf(
                PacketSnapshot.AddEntity.class,
                MinecraftSnapshotFactory.create(PLAYER, 10, 1, WireFlow.CLIENTBOUND, addPacket)
        );
        assertEquals(88, add.entityId());
        assertEquals(uuid.toString(), add.uuid());
        assertEquals("minecraft:player", add.entityTypeId());
        assertTrue(add.player());
        assertEquals(1.5, add.x());
        assertEquals(64.0, add.y());
        assertEquals(-2.5, add.z());
        assertEquals(addPacket.getXRot(), add.xRot());
        assertEquals(addPacket.getYRot(), add.yRot());
        assertEquals(addPacket.getYHeadRot(), add.yHeadRot());

        PacketSnapshot.RemoveEntities remove = assertInstanceOf(
                PacketSnapshot.RemoveEntities.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 10, 2, WireFlow.CLIENTBOUND,
                        new ClientboundRemoveEntitiesPacket(88, 89, 90)
                )
        );
        assertEquals(3, remove.entityIds().size());
        assertEquals(88, remove.entityIds().get(0));
        assertEquals(90, remove.entityIds().get(2));

        Holder<net.minecraft.world.level.dimension.DimensionType> dimType =
                Holder.direct((net.minecraft.world.level.dimension.DimensionType) null);
        ResourceKey<net.minecraft.world.level.Level> dimension =
                ResourceKey.create(Registries.DIMENSION, Identifier.parse("minecraft:overworld"));
        CommonPlayerSpawnInfo spawn = new CommonPlayerSpawnInfo(
                dimType, dimension,
                GameType.SURVIVAL, Optional.of(GameType.CREATIVE), true, Optional.empty(), 12, 63
        );
        PacketSnapshot.Respawn respawn = assertInstanceOf(
                PacketSnapshot.Respawn.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 10, 3, WireFlow.CLIENTBOUND,
                        new ClientboundRespawnPacket(spawn, (byte) 2)
                )
        );
        assertEquals("minecraft:overworld", respawn.dimension());
        assertEquals("", respawn.dimensionType());
        assertEquals("SURVIVAL", respawn.gameType());
        assertEquals("CREATIVE", respawn.previousGameType());
        assertTrue(respawn.flat());
        assertEquals(12, respawn.portalCooldown());
        assertEquals(63, respawn.seaLevel());
        assertEquals((byte) 2, respawn.dataToKeep());

        RegistryFriendlyByteBuf infoBuf = new RegistryFriendlyByteBuf(
                Unpooled.buffer(),
                RegistryAccess.EMPTY
        );
        ClientboundPlayerInfoUpdatePacket infoPacket;
        try
        {
            infoBuf.writeEnumSet(
                    EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER),
                    ClientboundPlayerInfoUpdatePacket.Action.class
            );
            infoBuf.writeVarInt(1);
            infoBuf.writeUUID(uuid);
            infoBuf.writeUtf("Alice");
            infoBuf.writeVarInt(0);
            infoPacket = ClientboundPlayerInfoUpdatePacket.STREAM_CODEC.decode(infoBuf);
        }
        finally
        {
            infoBuf.release();
        }
        PacketSnapshot.PlayerInfoUpdate info = assertInstanceOf(
                PacketSnapshot.PlayerInfoUpdate.class,
                MinecraftSnapshotFactory.create(PLAYER, 10, 4, WireFlow.CLIENTBOUND, infoPacket)
        );
        assertTrue(info.addPlayer());
        assertEquals(1, info.entries().size());
        assertEquals(uuid.toString(), info.entries().get(0).profileId());
        assertEquals("Alice", info.entries().get(0).name());

        UUID second = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");
        PacketSnapshot.PlayerInfoRemove infoRemove = assertInstanceOf(
                PacketSnapshot.PlayerInfoRemove.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 10, 5, WireFlow.CLIENTBOUND,
                        new ClientboundPlayerInfoRemovePacket(List.of(uuid, second))
                )
        );
        assertEquals(2, infoRemove.profileIds().size());
        assertEquals(uuid.toString(), infoRemove.profileIds().get(0));
        assertEquals(second.toString(), infoRemove.profileIds().get(1));
    }

    @Test
    void localCorrectionAndHeldSlotMotionSnapshotsCopyExactFields()
    {
        PositionMoveRotation change = new PositionMoveRotation(
                new Vec3(10, 70, 30),
                new Vec3(0, 0, 0), 180.0F, 5.0F
        );
        Set<Relative> relatives = Set.of(Relative.Y, Relative.Y_ROT);
        PacketSnapshot.PlayerPosition pos = assertInstanceOf(
                PacketSnapshot.PlayerPosition.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 11, 1, WireFlow.CLIENTBOUND,
                        new ClientboundPlayerPositionPacket(7, change, relatives)
                )
        );
        assertEquals(7, pos.entityId());
        assertEquals(10.0, pos.x());
        assertEquals(70.0, pos.y());
        assertEquals(30.0, pos.z());
        assertEquals(180.0F, pos.yRot());
        assertEquals(5.0F, pos.xRot());
        assertEquals(Relative.pack(relatives), pos.relativesMask());

        PacketSnapshot.PlayerRotation rotation =
                assertInstanceOf(
                        PacketSnapshot.PlayerRotation.class,
                        MinecraftSnapshotFactory.create(
                                PLAYER, 11, 2, WireFlow.CLIENTBOUND,
                                new ClientboundPlayerRotationPacket(45.0F, true, -10.0F, false)
                        )
                );
        assertEquals(45.0F, rotation.yRot());
        assertTrue(rotation.relativeY());
        assertEquals(-10.0F, rotation.xRot());
        assertFalse(rotation.relativeX());

        PacketSnapshot.SetHeldSlot held = assertInstanceOf(
                PacketSnapshot.SetHeldSlot.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 11, 3, WireFlow.CLIENTBOUND,
                        new ClientboundSetHeldSlotPacket(4)
                )
        );
        assertEquals(4, held.slot());

        PacketSnapshot.SetEntityMotion motion = assertInstanceOf(
                PacketSnapshot.SetEntityMotion.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 11, 4, WireFlow.CLIENTBOUND,
                        new ClientboundSetEntityMotionPacket(99, new Vec3(0.1, 0.2, 0.3))
                )
        );
        assertEquals(99, motion.entityId());
        assertEquals(0.1, motion.deltaX());
        assertEquals(0.2, motion.deltaY());
        assertEquals(0.3, motion.deltaZ());
    }

    @Test
    void typedLmpSeqPayloadCopiesExactBodyAndBounds()
    {
        byte[] element = new byte[40];
        for (int i = 0; i < element.length; i++) element[i] = (byte) (i + 1);
        LmpSeqPayload payload = new LmpSeqPayload(1, 123L, element);
        byte[] expected = payload.encodedBody().copy();

        for (boolean clientbound : new boolean[]{false, true})
        {
            Object packet = clientbound
                            ? new ClientboundCustomPayloadPacket(payload)
                            : new ServerboundCustomPayloadPacket(payload);
            PacketSnapshot.CustomPayload snapshot = assertInstanceOf(
                    PacketSnapshot.CustomPayload.class,
                    MinecraftSnapshotFactory.create(
                            PLAYER, 12, clientbound ? 2 : 1,
                            clientbound ? WireFlow.CLIENTBOUND : WireFlow.SERVERBOUND,
                            (net.minecraft.network.protocol.Packet<?>) packet
                    )
            );
            assertEquals("lmp-netplay:seq", snapshot.payloadTypeId());
            assertFalse(snapshot.payloadTruncated());
            assertArrayEquals(expected, snapshot.payloadBytes().copy());
            byte[] mutated = snapshot.payloadBytes().copy();
            mutated[0] = 99;
            assertEquals(1, snapshot.payloadBytes().byteAt(0));
        }
        assertEquals(OwnedBytes.EMPTY.length(), 0);
    }

    @Test
    void equipmentUpdateBatchAndOwnedBatchesCopySourceStorage()
    {
        int stoneId = BuiltInRegistries.ITEM.getId(Items.STONE);
        var update = new com.mmujtabamain.lmpmc.capture.EquipmentUpdate(
                EquipmentSlot.MAINHAND.getId(),
                EquipmentSlot.MAINHAND.getName(), stoneId, 1, new OwnedBytes(new byte[]{1, 2}), false
        );
        var source = new com.mmujtabamain.lmpmc.capture.EquipmentUpdate[]{update};
        var batch = new com.mmujtabamain.lmpmc.capture.EquipmentUpdateBatch(source);
        source[0] = null;
        assertEquals(1, batch.size());
        assertEquals(stoneId, batch.get(0).itemId());
        byte[] bytes = batch.get(0).encodedStack().copy();
        bytes[0] = 99;
        assertEquals(1, batch.get(0).encodedStack().byteAt(0));
    }
}
