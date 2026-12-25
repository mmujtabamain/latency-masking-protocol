package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.PlayerIdentity;
import com.mmujtabamain.lmpmc.capture.WireFlow;
import com.mmujtabamain.lmpmc.lmp.LmpPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ServerSnapshotFactoryTest
{
    private static final PlayerIdentity PLAYER = new PlayerIdentity(42L, "uuid-42");

    @BeforeAll
    static void bootstrap()
    {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
    }

    @Test
    void serverboundPunchAndCommandPacketsAreTypedAndBoundToPlayer()
    {
        PacketSnapshot.Punch punch = assertInstanceOf(
                PacketSnapshot.Punch.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 9, 4, WireFlow.SERVERBOUND,
                        ServerboundPunchPacket.INSTANCE
                )
        );
        assertEquals(PLAYER, punch.playerIdentity());
        assertEquals(9, punch.connectionId());
        assertEquals(4, punch.sequence());
        assertEquals(WireFlow.SERVERBOUND, punch.flow());
        assertTrue(punch.packetTypeId().endsWith("punch"));

        PacketSnapshot.ChatCommand command = assertInstanceOf(
                PacketSnapshot.ChatCommand.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 9, 5, WireFlow.SERVERBOUND,
                        new ServerboundChatCommandPacket("say hello")
                )
        );
        assertEquals("say hello", command.command());
        assertFalse(command.signed());
        assertEquals(PLAYER, command.playerIdentity());

        PacketSnapshot.CommandSuggestion suggestion = assertInstanceOf(
                PacketSnapshot.CommandSuggestion.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 9, 6, WireFlow.SERVERBOUND,
                        new ServerboundCommandSuggestionPacket(12, "/gamemode")
                )
        );
        assertEquals(12, suggestion.transactionId());
        assertEquals("/gamemode", suggestion.command());

        PacketSnapshot.ClientCommand clientCommand = assertInstanceOf(
                PacketSnapshot.ClientCommand.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 9, 7, WireFlow.SERVERBOUND,
                        new ServerboundClientCommandPacket(
                                ServerboundClientCommandPacket.Action.PERFORM_RESPAWN)
                )
        );
        assertEquals("PERFORM_RESPAWN", clientCommand.action());
    }

    @Test
    void customPayloadCopiesBoundedBytesAndChannelWithoutRetainingPacket()
    {
        PacketSnapshot.CustomPayload payload = assertInstanceOf(
                PacketSnapshot.CustomPayload.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 3, 8, WireFlow.SERVERBOUND,
                        new ServerboundCustomPayloadPacket(new BrandPayload("lmp-test"))
                )
        );
        assertEquals(PLAYER, payload.playerIdentity());
        assertEquals("minecraft:brand", payload.payloadTypeId());
        assertFalse(payload.payloadTruncated());
        assertTrue(payload.payloadBytes().length() > 0);

        byte[] copy = payload.payloadBytes().copy();
        assertTrue(copy.length > 0);
        byte[] firstRead = payload.payloadBytes().copy();
        copy[0] = (byte) ~copy[0];
        assertArrayEquals(firstRead, payload.payloadBytes().copy());
        assertNotEquals(copy[0], payload.payloadBytes().byteAt(0));

        String huge = "x".repeat(MinecraftSnapshotFactory.MAX_CUSTOM_PAYLOAD_BYTES + 64);
        PacketSnapshot.CustomPayload truncated = assertInstanceOf(
                PacketSnapshot.CustomPayload.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 3, 9, WireFlow.SERVERBOUND,
                        new ServerboundCustomPayloadPacket(new BrandPayload(huge))
                )
        );
        assertTrue(truncated.payloadTruncated());
        assertEquals(MinecraftSnapshotFactory.MAX_CUSTOM_PAYLOAD_BYTES, truncated.payloadBytes().length());

        PacketSnapshot.CustomPayload lmp = assertInstanceOf(
                PacketSnapshot.CustomPayload.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 3, 10, WireFlow.SERVERBOUND,
                        new ServerboundCustomPayloadPacket(
                                new DiscardedPayload(Identifier.parse("lmp-netplay:lmp")))
                )
        );
        assertEquals("lmp-netplay:lmp", lmp.payloadTypeId());
        assertEquals(OwnedBytes.EMPTY, lmp.payloadBytes());
        assertFalse(lmp.payloadTruncated());

        PacketSnapshot.CustomPayload clientbound = assertInstanceOf(
                PacketSnapshot.CustomPayload.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 3, 11, WireFlow.CLIENTBOUND,
                        new ClientboundCustomPayloadPacket(new BrandPayload("server-brand"))
                )
        );
        assertEquals("minecraft:brand", clientbound.payloadTypeId());
        assertTrue(clientbound.payloadBytes().length() > 0);
        assertEquals(PLAYER, clientbound.playerIdentity());
    }

    @Test
    void typedLmpPayloadSnapshotsBothDirectionsCopyExactChannelAndRecordBytes()
    {
        byte[] record = {0x1E, 0x00, 0x00, 0x04, 0x11, 0x22, 0x33, 0x44};
        LmpPayload payload = new LmpPayload(4, record);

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
            assertEquals("lmp-netplay:lmp", snapshot.payloadTypeId());
            assertEquals(PLAYER, snapshot.playerIdentity());
            assertFalse(snapshot.payloadTruncated());
            assertEquals(1 + record.length, snapshot.payloadBytes().length());
            assertEquals(4, snapshot.payloadBytes().byteAt(0));
            byte[] bytes = snapshot.payloadBytes().copy();
            assertArrayEquals(record, java.util.Arrays.copyOfRange(bytes, 1, bytes.length));

            byte[] mutated = snapshot.payloadBytes().copy();
            mutated[1] = (byte) (mutated[1] ^ 0xFF);
            assertEquals(0x1E, snapshot.payloadBytes().byteAt(1));
            assertNotEquals(mutated[1], snapshot.payloadBytes().byteAt(1));
        }

        byte[] maxRecord = new byte[LmpPayload.PACKET_CEILING];
        for (int i = 0; i < maxRecord.length; i++) maxRecord[i] = (byte) (i * 13 + 1);
        LmpPayload maxPayload = new LmpPayload(3, maxRecord);
        PacketSnapshot.CustomPayload maxSnapshot = assertInstanceOf(
                PacketSnapshot.CustomPayload.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 12, 3, WireFlow.SERVERBOUND,
                        new ServerboundCustomPayloadPacket(maxPayload)
                )
        );
        assertFalse(maxSnapshot.payloadTruncated());
        assertEquals(1 + LmpPayload.PACKET_CEILING, maxSnapshot.payloadBytes().length());
        assertEquals(3, maxSnapshot.payloadBytes().byteAt(0));
        byte[] maxBytes = maxSnapshot.payloadBytes().copy();
        assertArrayEquals(maxRecord, java.util.Arrays.copyOfRange(maxBytes, 1, maxBytes.length));
    }

    @Test
    void clientboundBlockUpdatesAndEventsAreCapturedWithExactFields()
    {
        BlockPos pos = new BlockPos(10, 20, 30);
        int stoneId = Block.getId(Blocks.STONE.defaultBlockState());
        PacketSnapshot.BlockUpdate blockUpdate = assertInstanceOf(
                PacketSnapshot.BlockUpdate.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 5, 1, WireFlow.CLIENTBOUND,
                        new ClientboundBlockUpdatePacket(pos, Blocks.STONE.defaultBlockState())
                )
        );
        assertEquals(PLAYER, blockUpdate.playerIdentity());
        assertEquals(pos.asLong(), blockUpdate.blockPos());
        assertEquals(stoneId, blockUpdate.blockStateId());

        PacketSnapshot.BlockChangedAck ack = assertInstanceOf(
                PacketSnapshot.BlockChangedAck.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 5, 2, WireFlow.CLIENTBOUND,
                        new ClientboundBlockChangedAckPacket(55)
                )
        );
        assertEquals(55, ack.ackSequence());

        PacketSnapshot.BlockDestruction destruction = assertInstanceOf(
                PacketSnapshot.BlockDestruction.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 5, 3, WireFlow.CLIENTBOUND,
                        new ClientboundBlockDestructionPacket(7, pos, 4)
                )
        );
        assertEquals(7, destruction.breakerEntityId());
        assertEquals(pos.asLong(), destruction.blockPos());
        assertEquals(4, destruction.progress());

        PacketSnapshot.BlockEvent blockEvent = assertInstanceOf(
                PacketSnapshot.BlockEvent.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 5, 4, WireFlow.CLIENTBOUND,
                        new ClientboundBlockEventPacket(pos, Blocks.CHEST, 1, 2)
                )
        );
        assertEquals(pos.asLong(), blockEvent.blockPos());
        assertEquals(BuiltInRegistries.BLOCK.getId(Blocks.CHEST), blockEvent.blockId());
        assertEquals(1, blockEvent.b0());
        assertEquals(2, blockEvent.b1());

        PacketSnapshot.LevelEvent levelEvent = assertInstanceOf(
                PacketSnapshot.LevelEvent.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 5, 5, WireFlow.CLIENTBOUND,
                        new ClientboundLevelEventPacket(2001, pos, 5, true)
                )
        );
        assertEquals(2001, levelEvent.eventType());
        assertEquals(5, levelEvent.data());
        assertEquals(pos.asLong(), levelEvent.blockPos());
        assertTrue(levelEvent.global());
    }

    @Test
    void sectionBlocksUpdateCopiesAllPositionsAndStates()
    {
        int stoneId = Block.getId(Blocks.STONE.defaultBlockState());
        SectionPos section = SectionPos.of(1, 2, 3);
        short rel1 = 0x001;
        short rel2 = 0x102;
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        ClientboundSectionBlocksUpdatePacket packet;
        try
        {
            SectionPos.STREAM_CODEC.encode(buf, section);
            buf.writeVarInt(2);
            buf.writeVarLong(((long) stoneId << 12) | (rel1 & 0xFFFL));
            buf.writeVarLong(((long) stoneId << 12) | (rel2 & 0xFFFL));
            packet = ClientboundSectionBlocksUpdatePacket.STREAM_CODEC.decode(buf);
        }
        finally
        {
            buf.release();
        }

        PacketSnapshot.SectionBlocksUpdate snapshot = assertInstanceOf(
                PacketSnapshot.SectionBlocksUpdate.class,
                MinecraftSnapshotFactory.create(PLAYER, 6, 1, WireFlow.CLIENTBOUND, packet)
        );
        assertEquals(2, snapshot.updates().size());
        BlockPos expected1 = new BlockPos(
                section.minBlockX() + SectionPos.sectionRelativeX(rel1),
                section.minBlockY() + SectionPos.sectionRelativeY(rel1),
                section.minBlockZ() + SectionPos.sectionRelativeZ(rel1)
        );
        assertEquals(expected1.asLong(), snapshot.updates().get(0).blockPos());
        assertEquals(stoneId, snapshot.updates().get(0).blockStateId());
        assertEquals(PLAYER, snapshot.playerIdentity());
    }

    @Test
    void clientboundResultEffectsSoundParticlesExplodeAndAnimate()
    {
        Holder<SoundEvent> sound = Holder.direct(
                SoundEvent.createVariableRangeEvent(Identifier.parse("test:result_sound")));
        PacketSnapshot.Sound soundSnapshot = assertInstanceOf(
                PacketSnapshot.Sound.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 7, 1, WireFlow.CLIENTBOUND,
                        new ClientboundSoundPacket(
                                sound, SoundSource.BLOCKS, 1.5, 2.5, 3.5, 0.75F, 1.25F,
                                99L
                        )
                )
        );
        assertEquals("test:result_sound", soundSnapshot.soundId());
        assertEquals(SoundSource.BLOCKS.getName(), soundSnapshot.source());
        assertEquals(1.5, soundSnapshot.x());
        assertEquals(2.5, soundSnapshot.y());
        assertEquals(3.5, soundSnapshot.z());
        assertEquals(0.75F, soundSnapshot.volume());
        assertEquals(1.25F, soundSnapshot.pitch());
        assertEquals(99L, soundSnapshot.seed());

        PacketSnapshot.LevelParticles particles = assertInstanceOf(
                PacketSnapshot.LevelParticles.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 7, 2, WireFlow.CLIENTBOUND,
                        new ClientboundLevelParticlesPacket(
                                ParticleTypes.FLAME, true, false,
                                1.0, 2.0, 3.0, 0.1F, 0.2F, 0.3F, 0.4F, 0.5F, 0.6F, 7,
                                ClientboundLevelParticlesPacket.RandomizationType.ALTERNATIVE
                        )
                )
        );
        assertEquals("minecraft:flame", particles.particleTypeId());
        assertTrue(particles.overrideLimiter());
        assertFalse(particles.alwaysShow());
        assertEquals(7, particles.count());
        assertEquals("ALTERNATIVE", particles.randomizationType());

        PacketSnapshot.Explode explode = assertInstanceOf(
                PacketSnapshot.Explode.class,
                MinecraftSnapshotFactory.create(
                        PLAYER, 7, 3, WireFlow.CLIENTBOUND,
                        new ClientboundExplodePacket(
                                new Vec3(4.0, 5.0, 6.0), 2.5F, 9,
                                Optional.empty(), Optional.empty(), WeightedList.of()
                        )
                )
        );
        assertEquals(4.0, explode.x());
        assertEquals(5.0, explode.y());
        assertEquals(6.0, explode.z());
        assertEquals(2.5F, explode.radius());
        assertEquals(9, explode.blockCount());
        assertEquals("", explode.explosionParticleTypeId());
        assertEquals("", explode.explosionSoundId());

        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        ClientboundAnimatePacket animatePacket;
        try
        {
            buf.writeVarInt(123);
            buf.writeByte(ClientboundAnimatePacket.CRITICAL_HIT);
            animatePacket = ClientboundAnimatePacket.STREAM_CODEC.decode(buf);
        }
        finally
        {
            buf.release();
        }
        PacketSnapshot.Animate animate = assertInstanceOf(
                PacketSnapshot.Animate.class,
                MinecraftSnapshotFactory.create(PLAYER, 7, 4, WireFlow.CLIENTBOUND, animatePacket)
        );
        assertEquals(123, animate.entityId());
        assertEquals(ClientboundAnimatePacket.CRITICAL_HIT, animate.action());
    }

    @Test
    void soundEntityPacketSnapshotCopiesHolderSourceAndEntityId()
    {
        Holder<SoundEvent> sound = BuiltInRegistries.SOUND_EVENT.getAny().orElseThrow();
        RegistryAccess access = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
        ClientboundSoundEntityPacket packet;
        try
        {
            SoundEvent.STREAM_CODEC.encode(buf, sound);
            buf.writeEnum(SoundSource.PLAYERS);
            buf.writeVarInt(77);
            buf.writeFloat(0.5F);
            buf.writeFloat(1.5F);
            buf.writeLong(1234L);
            packet = ClientboundSoundEntityPacket.STREAM_CODEC.decode(buf);
        }
        finally
        {
            buf.release();
        }

        PacketSnapshot.SoundEntity snapshot = assertInstanceOf(
                PacketSnapshot.SoundEntity.class,
                MinecraftSnapshotFactory.create(PLAYER, 8, 1, WireFlow.CLIENTBOUND, packet)
        );
        assertEquals(sound.unwrapKey().orElseThrow().identifier().toString(), snapshot.soundId());
        assertEquals(SoundSource.PLAYERS.getName(), snapshot.source());
        assertEquals(77, snapshot.entityId());
        assertEquals(0.5F, snapshot.volume());
        assertEquals(1.5F, snapshot.pitch());
        assertEquals(1234L, snapshot.seed());
        assertEquals(PLAYER, snapshot.playerIdentity());
    }
}
