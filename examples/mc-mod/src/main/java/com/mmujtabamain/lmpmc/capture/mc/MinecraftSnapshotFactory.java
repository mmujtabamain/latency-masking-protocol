package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.BlockUpdate;
import com.mmujtabamain.lmpmc.capture.BlockUpdateBatch;
import com.mmujtabamain.lmpmc.capture.EntityIdBatch;
import com.mmujtabamain.lmpmc.capture.EquipmentUpdate;
import com.mmujtabamain.lmpmc.capture.EquipmentUpdateBatch;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.capture.OwnedStrings;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.PlayerIdentity;
import com.mmujtabamain.lmpmc.capture.PlayerInfoBatch;
import com.mmujtabamain.lmpmc.capture.PlayerInfoEntry;
import com.mmujtabamain.lmpmc.capture.WireFlow;
import com.mmujtabamain.lmpmc.lmp.LmpPayload;
import com.mmujtabamain.lmpmc.lmp.LmpSeqPayload;
import com.mojang.datafixers.util.Pair;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerRotationPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.protocol.game.CommonPlayerSpawnInfo;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.network.protocol.game.VecDelta;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Type-dispatched snapshot builder. Runs on the hook thread and copies everything needed once
 * into owned primitives/immutable values; the packet itself is never retained.
 */
public final class MinecraftSnapshotFactory
{
    /** Upper bound for copied custom payload bytes; larger payloads are truncated and flagged. */
    public static final int MAX_CUSTOM_PAYLOAD_BYTES = 8192;
    /** Upper bound for copied raw move-entity delta bytes; larger deltas are flagged. */
    public static final int MAX_MOVE_DELTA_BYTES = 4096;

    private MinecraftSnapshotFactory() { }

    public static PacketSnapshot create(long connectionId, long sequence, WireFlow flow, Packet<?> packet)
    {
        return create(PlayerIdentity.NONE, connectionId, sequence, flow, packet);
    }

    public static PacketSnapshot create(PlayerIdentity playerIdentity, long connectionId, long sequence,
        WireFlow flow, Packet<?> packet)
    {
        String typeId = packet.type().id().toString();

        if (packet instanceof ServerboundMovePlayerPacket move)
        {
            return new PacketSnapshot.MovePlayer(playerIdentity, connectionId, sequence, flow, typeId,
                move.hasPosition(), move.hasRotation(),
                move.getX(0.0), move.getY(0.0), move.getZ(0.0),
                move.getYRot(0.0F), move.getXRot(0.0F),
                move.isOnGround(), move.horizontalCollision());
        }
        if (packet instanceof ServerboundMoveVehiclePacket move)
        {
            Vec3 position = move.movingTo().position();
            return new PacketSnapshot.MoveVehicle(playerIdentity, connectionId, sequence, flow, typeId,
                position.x, position.y, position.z,
                move.movingTo().yRot(), move.movingTo().xRot(), move.onGround());
        }
        if (packet instanceof ServerboundSetCarriedItemPacket carried)
        {
            return new PacketSnapshot.SetCarriedItem(playerIdentity, connectionId, sequence, flow,
                typeId, carried.getSlot());
        }
        if (packet instanceof ServerboundPlayerInputPacket input)
        {
            Input value = input.input();
            return new PacketSnapshot.PlayerInput(playerIdentity, connectionId, sequence, flow, typeId,
                value.forward(), value.backward(), value.left(), value.right(),
                value.jump(), value.shift(), value.sprint());
        }
        if (packet instanceof ServerboundUseItemOnPacket useOn)
        {
            BlockHitResult hit = useOn.hitResult();
            Vec3 location = hit.getLocation();
            BlockPos pos = hit.getBlockPos();
            return new PacketSnapshot.UseItemOn(playerIdentity, connectionId, sequence, flow, typeId,
                handId(useOn.hand()), pos.asLong(), hit.getDirection().get3DDataValue(),
                location.x, location.y, location.z,
                hit.isInside(), hit.isWorldBorderHit(), useOn.sequence());
        }
        if (packet instanceof ServerboundUseItemPacket useItem)
        {
            return new PacketSnapshot.UseItem(playerIdentity, connectionId, sequence, flow, typeId,
                handId(useItem.hand()), useItem.sequence(), useItem.yRot(), useItem.xRot());
        }
        if (packet instanceof ServerboundPlayerActionPacket action)
        {
            return new PacketSnapshot.PlayerAction(playerIdentity, connectionId, sequence, flow, typeId,
                action.getPos().asLong(), action.getDirection().get3DDataValue(),
                action.getAction().name(), action.getSequence());
        }
        if (packet instanceof ServerboundInteractPacket interact)
        {
            Vec3 location = interact.location();
            return new PacketSnapshot.Interact(playerIdentity, connectionId, sequence, flow, typeId,
                interact.entityId(), handId(interact.hand()),
                location.x, location.y, location.z, interact.usingSecondaryAction());
        }
        if (packet instanceof ServerboundAttackPacket attack)
        {
            return new PacketSnapshot.Attack(playerIdentity, connectionId, sequence, flow, typeId,
                attack.entityId());
        }
        if (packet instanceof ServerboundPunchPacket)
        {
            return new PacketSnapshot.Punch(playerIdentity, connectionId, sequence, flow, typeId);
        }
        if (packet instanceof ServerboundPlayerCommandPacket command)
        {
            return new PacketSnapshot.PlayerCommand(playerIdentity, connectionId, sequence, flow, typeId,
                command.getId(), command.getAction().name(), command.getData());
        }
        if (packet instanceof ServerboundAcceptTeleportationPacket teleport)
        {
            return new PacketSnapshot.AcceptTeleportation(playerIdentity, connectionId, sequence, flow,
                typeId, teleport.id(), teleport.x(), teleport.y(), teleport.z(),
                teleport.yRot(), teleport.xRot());
        }
        if (packet instanceof ServerboundChatCommandPacket command)
        {
            return new PacketSnapshot.ChatCommand(playerIdentity, connectionId, sequence, flow, typeId,
                command.command(), false);
        }
        if (packet instanceof ServerboundChatCommandSignedPacket command)
        {
            return new PacketSnapshot.ChatCommand(playerIdentity, connectionId, sequence, flow, typeId,
                command.command(), true);
        }
        if (packet instanceof ServerboundCommandSuggestionPacket suggestion)
        {
            return new PacketSnapshot.CommandSuggestion(playerIdentity, connectionId, sequence, flow,
                typeId, suggestion.id(), suggestion.command());
        }
        if (packet instanceof ServerboundClientCommandPacket command)
        {
            return new PacketSnapshot.ClientCommand(playerIdentity, connectionId, sequence, flow,
                typeId, command.getAction().name());
        }
        if (packet instanceof ServerboundCustomPayloadPacket payload)
        {
            return customPayload(playerIdentity, connectionId, sequence, flow, typeId, payload,
                payload.payload(), false);
        }
        if (packet instanceof ClientboundCustomPayloadPacket payload)
        {
            return customPayload(playerIdentity, connectionId, sequence, flow, typeId, payload,
                payload.payload(), true);
        }
        if (packet instanceof ClientboundBlockUpdatePacket update)
        {
            return new PacketSnapshot.BlockUpdate(playerIdentity, connectionId, sequence, flow,
                typeId, update.getPos().asLong(), Block.getId(update.getBlockState()));
        }
        if (packet instanceof ClientboundEntityPositionSyncPacket sync)
        {
            PositionPath path = sync.position();
            Vec3 end = path != null ? path.endPosition() : Vec3.ZERO;
            int stepCount = path instanceof PositionPath.Stepped stepped ? stepped.steps().size() : 0;
            String pathType = path != null ? path.type().name() : "";
            return new PacketSnapshot.EntityPositionSync(playerIdentity, connectionId, sequence, flow,
                typeId, sync.id(), end.x, end.y, end.z, sync.yRot(), sync.xRot(), sync.yHeadRot(),
                sync.onGround(), stepCount, pathType);
        }
        if (packet instanceof ClientboundMoveEntityPacket move)
        {
            VecDelta delta = move.getPositionDelta();
            int entityId = PacketFieldAccessor.readInt(move, ClientboundMoveEntityPacket.class,
                "entityId", -1);
            DeltaBytes encoded = encodeDelta(delta);
            return new PacketSnapshot.MoveEntity(playerIdentity, connectionId, sequence, flow,
                typeId, entityId, delta != null ? delta.stepCount() : 0,
                delta != null && delta.hasDeltaX(), delta != null && delta.hasDeltaZ(),
                encoded.bytes(), encoded.truncated(), move.getYRot(), move.getXRot(),
                move.isOnGround(), move.hasPosition(), move.hasRotation());
        }
        if (packet instanceof ClientboundTeleportEntityPacket teleport)
        {
            PositionMoveRotation change = teleport.change();
            Vec3 pos = change.position();
            Vec3 delta = change.deltaMovement();
            return new PacketSnapshot.TeleportEntity(playerIdentity, connectionId, sequence, flow,
                typeId, teleport.id(), pos.x, pos.y, pos.z, delta.x, delta.y, delta.z,
                change.yRot(), change.xRot(), Relative.pack(teleport.relatives()),
                teleport.onGround());
        }
        if (packet instanceof ClientboundRotateHeadPacket head)
        {
            int entityId = PacketFieldAccessor.readInt(head, ClientboundRotateHeadPacket.class,
                "entityId", -1);
            return new PacketSnapshot.RotateHead(playerIdentity, connectionId, sequence, flow,
                typeId, entityId, head.getYHeadRot());
        }
        if (packet instanceof ClientboundMoveVehiclePacket vehicle)
        {
            Vec3 pos = vehicle.movingTo().position();
            return new PacketSnapshot.MoveVehicle(playerIdentity, connectionId, sequence, flow,
                typeId, pos.x, pos.y, pos.z, vehicle.movingTo().yRot(),
                vehicle.movingTo().xRot(), false, PacketSnapshot.MoveVehicle.UNKNOWN_ENTITY_ID);
        }
        if (packet instanceof ClientboundSetEntityDataPacket data)
        {
            boolean hasSharedFlags = false;
            boolean hasPose = false;
            boolean hasLivingFlags = false;
            byte sharedFlags = 0;
            int poseId = 0;
            byte livingFlags = 0;
            for (SynchedEntityData.DataValue<?> value : data.packedItems())
            {
                if (value == null) continue;
                Object raw = value.value();
                if (value.id() == 0 && raw instanceof Byte flags)
                {
                    hasSharedFlags = true;
                    sharedFlags = flags;
                }
                else if (value.id() == 6 && raw instanceof Pose pose)
                {
                    hasPose = true;
                    poseId = pose.id();
                }
                else if (value.id() == 8 && raw instanceof Byte flags)
                {
                    hasLivingFlags = true;
                    livingFlags = flags;
                }
            }
            return new PacketSnapshot.SetEntityData(playerIdentity, connectionId, sequence, flow,
                typeId, data.id(), hasSharedFlags, sharedFlags, hasPose, poseId, hasLivingFlags,
                livingFlags);
        }
        if (packet instanceof ClientboundSetEquipmentPacket equipment)
        {
            List<EquipmentUpdate> updates = new ArrayList<>();
            for (Pair<EquipmentSlot, ItemStack> pair : equipment.getSlots())
            {
                EquipmentSlot slot = pair.getFirst();
                if (slot != EquipmentSlot.MAINHAND && slot != EquipmentSlot.OFFHAND) continue;
                ItemStack stack = pair.getSecond() != null ? pair.getSecond() : ItemStack.EMPTY;
                ItemStackSnapshots.EncodedStack encoded =
                    ItemStackSnapshots.encode(stack, EquipmentUpdate.MAX_STACK_BYTES);
                int itemId = stack.isEmpty() ? 0 : BuiltInRegistries.ITEM.getId(stack.getItem());
                updates.add(new EquipmentUpdate(slot.getId(), slot.getName(), itemId, stack.getCount(),
                    encoded.bytes(), encoded.truncated()));
            }
            return new PacketSnapshot.SetEquipment(playerIdentity, connectionId, sequence, flow,
                typeId, equipment.getEntity(),
                new EquipmentUpdateBatch(updates.toArray(EquipmentUpdate[]::new)));
        }
        if (packet instanceof ClientboundAddEntityPacket add)
        {
            EntityType<?> entityType = add.getType();
            String entityTypeId = entityType != null
                ? EntityType.getKey(entityType).toString() : "";
            boolean player = entityType == EntityTypes.PLAYER;
            UUID uuid = add.getUUID();
            return new PacketSnapshot.AddEntity(playerIdentity, connectionId, sequence, flow, typeId,
                add.getId(), uuid != null ? uuid.toString() : "", entityTypeId, player,
                add.getX(), add.getY(), add.getZ(), add.getYRot(), add.getXRot(),
                add.getYHeadRot());
        }
        if (packet instanceof ClientboundRemoveEntitiesPacket remove)
        {
            return new PacketSnapshot.RemoveEntities(playerIdentity, connectionId, sequence, flow,
                typeId, new EntityIdBatch(remove.entityIds().toIntArray()));
        }
        if (packet instanceof ClientboundRespawnPacket respawn)
        {
            CommonPlayerSpawnInfo info = respawn.commonPlayerSpawnInfo();
            String dimension = info.dimension().identifier().toString();
            String dimensionType = info.dimensionType().unwrapKey()
                .map(key -> key.identifier().toString()).orElse("");
            String gameType = info.gameType().name();
            String previousGameType = info.previousGameType().map(Enum::name).orElse("");
            return new PacketSnapshot.Respawn(playerIdentity, connectionId, sequence, flow, typeId,
                dimension, dimensionType, gameType, previousGameType, info.isFlat(),
                info.portalCooldown(), info.seaLevel(), respawn.dataToKeep());
        }
        if (packet instanceof ClientboundPlayerInfoUpdatePacket info)
        {
            boolean addPlayer = info.actions()
                .contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER);
            List<PlayerInfoEntry> entries = new ArrayList<>();
            if (addPlayer)
            {
                for (ClientboundPlayerInfoUpdatePacket.Entry entry : info.entries())
                {
                    UUID id = entry.profileId();
                    String name = entry.profile() != null ? entry.profile().name() : "";
                    entries.add(new PlayerInfoEntry(id != null ? id.toString() : "",
                        name != null ? name : ""));
                }
            }
            return new PacketSnapshot.PlayerInfoUpdate(playerIdentity, connectionId, sequence, flow,
                typeId, addPlayer, new PlayerInfoBatch(entries.toArray(PlayerInfoEntry[]::new)));
        }
        if (packet instanceof ClientboundPlayerInfoRemovePacket remove)
        {
            List<String> ids = new ArrayList<>();
            for (UUID id : remove.profileIds()) ids.add(id != null ? id.toString() : "");
            return new PacketSnapshot.PlayerInfoRemove(playerIdentity, connectionId, sequence, flow,
                typeId, OwnedStrings.from(ids));
        }
        if (packet instanceof ClientboundPlayerPositionPacket position)
        {
            PositionMoveRotation change = position.change();
            Vec3 pos = change.position();
            return new PacketSnapshot.PlayerPosition(playerIdentity, connectionId, sequence, flow,
                typeId, position.id(), pos.x, pos.y, pos.z, change.yRot(), change.xRot(),
                Relative.pack(position.relatives()));
        }
        if (packet instanceof ClientboundPlayerRotationPacket rotation)
        {
            return new PacketSnapshot.PlayerRotation(playerIdentity, connectionId, sequence, flow,
                typeId, rotation.yRot(), rotation.relativeY(), rotation.xRot(),
                rotation.relativeX());
        }
        if (packet instanceof ClientboundSetHeldSlotPacket held)
        {
            return new PacketSnapshot.SetHeldSlot(playerIdentity, connectionId, sequence, flow,
                typeId, held.slot());
        }
        if (packet instanceof ClientboundSetEntityMotionPacket motion)
        {
            Vec3 movement = motion.movement();
            return new PacketSnapshot.SetEntityMotion(playerIdentity, connectionId, sequence, flow,
                typeId, motion.id(), movement.x, movement.y, movement.z);
        }
        if (packet instanceof ClientboundSectionBlocksUpdatePacket update)
        {
            List<BlockUpdate> updates = new ArrayList<>();
            update.runUpdates((pos, state) ->
                updates.add(new BlockUpdate(pos.asLong(), Block.getId(state))));
            return new PacketSnapshot.SectionBlocksUpdate(playerIdentity, connectionId, sequence, flow,
                typeId, new BlockUpdateBatch(updates.toArray(BlockUpdate[]::new)));
        }
        if (packet instanceof ClientboundBlockChangedAckPacket ack)
        {
            return new PacketSnapshot.BlockChangedAck(playerIdentity, connectionId, sequence, flow,
                typeId, ack.sequence());
        }
        if (packet instanceof ClientboundBlockDestructionPacket destruction)
        {
            return new PacketSnapshot.BlockDestruction(playerIdentity, connectionId, sequence, flow,
                typeId, destruction.getId(), destruction.getPos().asLong(),
                destruction.getProgress());
        }
        if (packet instanceof ClientboundBlockEventPacket event)
        {
            return new PacketSnapshot.BlockEvent(playerIdentity, connectionId, sequence, flow, typeId,
                event.getPos().asLong(), BuiltInRegistries.BLOCK.getId(event.getBlock()),
                event.getB0(), event.getB1());
        }
        if (packet instanceof ClientboundLevelEventPacket event)
        {
            return new PacketSnapshot.LevelEvent(playerIdentity, connectionId, sequence, flow, typeId,
                event.getType(), event.getData(), event.getPos().asLong(), event.isGlobalEvent());
        }
        if (packet instanceof ClientboundLevelParticlesPacket particles)
        {
            return new PacketSnapshot.LevelParticles(playerIdentity, connectionId, sequence, flow,
                typeId, particleTypeId(particles.particle()), particles.overrideLimiter(),
                particles.alwaysShow(), particles.x(), particles.y(), particles.z(),
                particles.xDist(), particles.yDist(), particles.zDist(),
                particles.xMaxSpeed(), particles.yMaxSpeed(), particles.zMaxSpeed(),
                particles.count(), particles.randomizationType().name());
        }
        if (packet instanceof ClientboundSoundPacket sound)
        {
            return new PacketSnapshot.Sound(playerIdentity, connectionId, sequence, flow, typeId,
                soundId(sound.getSound()), sound.getSource().getName(),
                sound.getX(), sound.getY(), sound.getZ(),
                sound.getVolume(), sound.getPitch(), sound.getSeed());
        }
        if (packet instanceof ClientboundSoundEntityPacket sound)
        {
            return new PacketSnapshot.SoundEntity(playerIdentity, connectionId, sequence, flow, typeId,
                soundId(sound.getSound()), sound.getSource().getName(), sound.getId(),
                sound.getVolume(), sound.getPitch(), sound.getSeed());
        }
        if (packet instanceof ClientboundExplodePacket explode)
        {
            Vec3 center = explode.center();
            return new PacketSnapshot.Explode(playerIdentity, connectionId, sequence, flow, typeId,
                center.x, center.y, center.z, explode.radius(), explode.blockCount(),
                optionalParticleTypeId(explode.explosionParticle()),
                explode.explosionSound().map(MinecraftSnapshotFactory::soundId).orElse(""));
        }
        if (packet instanceof ClientboundAnimatePacket animate)
        {
            return new PacketSnapshot.Animate(playerIdentity, connectionId, sequence, flow, typeId,
                animate.getId(), animate.getAction());
        }
        return new PacketSnapshot.Generic(playerIdentity, connectionId, sequence, flow, typeId);
    }

    private static PacketSnapshot.CustomPayload customPayload(PlayerIdentity playerIdentity,
        long connectionId, long sequence, WireFlow flow, String typeId, Packet<?> packet,
        CustomPacketPayload payload, boolean clientbound)
    {
        PayloadBytes copied = copyPayloadBytes(packet, payload, clientbound);
        return new PacketSnapshot.CustomPayload(playerIdentity, connectionId, sequence, flow, typeId,
            payload.type().id().toString(), copied.bytes(), copied.truncated());
    }

    /**
     * Re-encodes only the payload body (after the channel identifier) into a fresh bounded buffer.
     * The typed LMP payload is copied directly from its immutable channel+record body so it does
     * not depend on codec lookup at hook time and remains exact even without loader mixins.
     * Unknown payloads decoded as DiscardedPayload have no retained bytes in vanilla, so they
     * snapshot with an empty payload while known/registered payloads are copied in full up to the
     * configured bound. The original packet and its buffers are never touched.
     */
    private static PayloadBytes copyPayloadBytes(Packet<?> packet, CustomPacketPayload payload,
        boolean clientbound)
    {
        if (payload instanceof LmpPayload lmp)
        {
            return new PayloadBytes(lmp.encodedBody(), false);
        }
        if (payload instanceof LmpSeqPayload seq)
        {
            return new PayloadBytes(seq.encodedBody(), false);
        }
        if (clientbound && packet instanceof ClientboundCustomPayloadPacket play)
        {
            PayloadBytes playBytes = encodePayload(play, true);
            if (playBytes != null) return playBytes;
            PayloadBytes configBytes = encodePayload(play, false);
            return configBytes != null ? configBytes : PayloadBytes.EMPTY;
        }
        if (packet instanceof ServerboundCustomPayloadPacket serverbound)
        {
            PayloadBytes playBytes = encodePayload(serverbound, true);
            if (playBytes != null) return playBytes;
            PayloadBytes configBytes = encodePayload(serverbound, false);
            if (configBytes != null) return configBytes;
        }
        return PayloadBytes.EMPTY;
    }

    private static PayloadBytes encodePayload(Packet<?> packet, boolean registryView)
    {
        ByteBuf raw = Unpooled.buffer();
        try
        {
            FriendlyByteBuf buf = registryView
                ? new RegistryFriendlyByteBuf(raw, RegistryAccess.EMPTY)
                : new FriendlyByteBuf(raw);
            if (packet instanceof ServerboundCustomPayloadPacket serverbound)
            {
                ServerboundCustomPayloadPacket.STREAM_CODEC.encode(buf, serverbound);
            }
            else if (packet instanceof ClientboundCustomPayloadPacket clientbound)
            {
                if (registryView)
                {
                    ClientboundCustomPayloadPacket.GAMEPLAY_STREAM_CODEC
                        .encode((RegistryFriendlyByteBuf) buf, clientbound);
                }
                else
                {
                    ClientboundCustomPayloadPacket.CONFIG_STREAM_CODEC.encode(buf, clientbound);
                }
            }
            else
            {
                return null;
            }

            buf.readIdentifier();
            int readable = buf.readableBytes();
            int toCopy = Math.min(Math.max(readable, 0), MAX_CUSTOM_PAYLOAD_BYTES);
            byte[] bytes = new byte[toCopy];
            buf.readBytes(bytes);
            return new PayloadBytes(new OwnedBytes(bytes), readable > toCopy);
        }
        catch (Throwable ignored)
        {
            return null;
        }
        finally
        {
            raw.release();
        }
    }

    private static int handId(InteractionHand hand)
    {
        return hand == InteractionHand.OFF_HAND ? 1 : 0;
    }

    private static String soundId(Holder<SoundEvent> holder)
    {
        if (holder == null) return "";
        return holder.unwrapKey().map(key -> key.identifier().toString())
            .orElseGet(() -> holder.value().location().toString());
    }

    private static String particleTypeId(ParticleOptions particle)
    {
        if (particle == null) return "";
        net.minecraft.resources.Identifier id = BuiltInRegistries.PARTICLE_TYPE.getKey(particle.getType());
        return id != null ? id.toString() : "";
    }

    private static String optionalParticleTypeId(Optional<ParticleOptions> particle)
    {
        return particle.map(MinecraftSnapshotFactory::particleTypeId).orElse("");
    }

    private static DeltaBytes encodeDelta(VecDelta delta)
    {
        if (delta == null) return new DeltaBytes(OwnedBytes.EMPTY, false);
        ByteBuf raw = Unpooled.buffer();
        try
        {
            VecDelta.write(new FriendlyByteBuf(raw), delta);
            int readable = raw.readableBytes();
            int toCopy = Math.min(Math.max(readable, 0), MAX_MOVE_DELTA_BYTES);
            byte[] bytes = new byte[toCopy];
            raw.readBytes(bytes);
            return new DeltaBytes(new OwnedBytes(bytes), readable > toCopy);
        }
        catch (Throwable ignored)
        {
            return new DeltaBytes(OwnedBytes.EMPTY, true);
        }
        finally
        {
            raw.release();
        }
    }

    private record PayloadBytes(OwnedBytes bytes, boolean truncated)
    {
        private static final PayloadBytes EMPTY = new PayloadBytes(OwnedBytes.EMPTY, false);
    }

    private record DeltaBytes(OwnedBytes bytes, boolean truncated) { }
}
