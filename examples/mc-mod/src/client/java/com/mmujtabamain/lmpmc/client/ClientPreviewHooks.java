package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.lmp.LmpClientSession;
import com.mmujtabamain.lmpmc.preview.PreviewElements;
import com.mmujtabamain.lmpmc.preview.PreviewElements.Hand;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.AuthoritativeMovement;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;
import com.mmujtabamain.lmpmc.preview.PreviewPolicy;
import com.mojang.datafixers.util.Pair;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Client-thread authoritative packet hooks. When a remote player or previewed block has an active
 * preview, authoritative server state replaces it directly (snap/head/pose/flags/hand/block
 * literal) with no interpolation or ghost restoration; every authoritative key raises the
 * policy's stale-preview barrier until COVERAGE.
 */
public final class ClientPreviewHooks
{
    private ClientPreviewHooks() { }

    private static PreviewPolicy policy()
    {
        LmpClientSession session = ClientLmp.currentSession();
        if (session == null || !session.isActive() || !session.isOwnerThread()) return null;
        return session.policy();
    }

    private static boolean isRemotePlayer(Entity entity)
    {
        Minecraft minecraft = Minecraft.getInstance();
        return entity instanceof Player player && minecraft.player != null
            && player.getId() != minecraft.player.getId() && player != minecraft.player
            && !player.isLocalPlayer() && !player.isRemoved();
    }

    // ---------------------------------------------------------------------
    // Authoritative movement/rotation/vehicle: direct replacement, no interpolation
    // ---------------------------------------------------------------------

    public static boolean onMoveEntity(ClientPacketListener listener, ClientboundMoveEntityPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null || listener.getLevel() == null) return false;
        try
        {
            Entity entity = packet.getEntity(listener.getLevel());
            if (!isRemotePlayer(entity)) return false;
            int entityId = entity.getId();
            boolean hasPosition = packet.hasPosition();
            double x = 0.0, y = 0.0, z = 0.0;
            PositionPathAccess path = null;
            if (hasPosition)
            {
                var decoded = packet.getPositionDelta().decode(entity.getPositionCodec());
                if (decoded == null) return false;
                Vec3 end = decoded.endPosition();
                x = end.x;
                y = end.y;
                z = end.z;
                path = new PositionPathAccess(decoded);
            }
            boolean hasRotation = packet.hasRotation();
            float yRot = hasRotation ? packet.getYRot() : 0.0F;
            float xRot = hasRotation ? packet.getXRot() : 0.0F;
            AuthoritativeMovement update = new AuthoritativeMovement(hasPosition, x, y, z,
                hasRotation, yRot, xRot, false, 0.0F, true, packet.isOnGround(), false, 0);
            PreviewPolicy.AuthoritativeMovementDecision decision =
                policy.onAuthoritativeMovementChecked(entityId, update);
            if (decision == PreviewPolicy.AuthoritativeMovementDecision.PASS_THROUGH) return false;
            if (path != null)
            {
                entity.getPositionCodec().setBase(path.path().endPosition());
            }
            return true;
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    public static boolean onEntityPositionSync(ClientPacketListener listener,
        ClientboundEntityPositionSyncPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null || listener.getLevel() == null) return false;
        try
        {
            Entity entity = listener.getLevel().getEntity(packet.id());
            if (!isRemotePlayer(entity)) return false;
            var path = packet.position();
            if (path == null) return false;
            Vec3 end = path.endPosition();
            AuthoritativeMovement update = new AuthoritativeMovement(true, end.x, end.y, end.z,
                true, packet.yRot(), packet.xRot(), true, packet.yHeadRot(), true,
                packet.onGround(), false, 0);
            PreviewPolicy.AuthoritativeMovementDecision decision =
                policy.onAuthoritativeMovementChecked(entity.getId(), update);
            if (decision == PreviewPolicy.AuthoritativeMovementDecision.PASS_THROUGH) return false;
            entity.getPositionCodec().setBase(end);
            return true;
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    public static boolean onTeleportEntity(ClientPacketListener listener,
        ClientboundTeleportEntityPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null || listener.getLevel() == null) return false;
        try
        {
            Entity entity = listener.getLevel().getEntity(packet.id());
            if (!isRemotePlayer(entity)) return false;
            PositionMoveRotation current = PositionMoveRotation.of(entity);
            PositionMoveRotation absolute = PositionMoveRotation.calculateAbsolute(packet.change(),
                current, packet.relatives());
            Vec3 pos = absolute.position();
            AuthoritativeMovement update = new AuthoritativeMovement(true, pos.x, pos.y, pos.z,
                true, absolute.yRot(), absolute.xRot(), false, 0.0F, true, packet.onGround(),
                false, 0);
            PreviewPolicy.AuthoritativeMovementDecision decision =
                policy.onAuthoritativeMovementChecked(entity.getId(), update);
            if (decision == PreviewPolicy.AuthoritativeMovementDecision.PASS_THROUGH) return false;
            entity.setDeltaMovement(absolute.deltaMovement());
            entity.getPositionCodec().setBase(pos);
            return true;
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    public static boolean onRotateHead(ClientPacketListener listener, ClientboundRotateHeadPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null || listener.getLevel() == null) return false;
        try
        {
            Entity entity = packet.getEntity(listener.getLevel());
            if (!isRemotePlayer(entity)) return false;
            AuthoritativeMovement update = new AuthoritativeMovement(false, 0.0, 0.0, 0.0, false,
                0.0F, 0.0F, true, packet.getYHeadRot(), false, false, false, 0);
            return policy.onAuthoritativeMovementChecked(entity.getId(), update).handled();
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    public static boolean onMoveVehicle(ClientPacketListener listener, ClientboundMoveVehiclePacket packet)
    {
        PreviewPolicy policy = policy();
        Minecraft minecraft = Minecraft.getInstance();
        if (policy == null || minecraft.player == null) return false;
        try
        {
            Entity vehicle = minecraft.player.getVehicle();
            if (vehicle == null || vehicle == minecraft.player) return false;
            if (!(vehicle instanceof Player) || !isRemotePlayer(vehicle)) return false;
            var movingTo = packet.movingTo();
            Vec3 pos = movingTo.position();
            AuthoritativeMovement update = new AuthoritativeMovement(true, pos.x, pos.y, pos.z,
                true, movingTo.yRot(), movingTo.xRot(), false, 0.0F, false, false, false, 0);
            PreviewPolicy.AuthoritativeMovementDecision decision =
                policy.onAuthoritativeMovementChecked(vehicle.getId(), update);
            if (decision == PreviewPolicy.AuthoritativeMovementDecision.PASS_THROUGH) return false;
            vehicle.getPositionCodec().setBase(pos);
            return true;
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    // ---------------------------------------------------------------------
    // Authoritative block updates
    // ---------------------------------------------------------------------

    public static void onBlockUpdate(ClientPacketListener listener, ClientboundBlockUpdatePacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null) return;
        try
        {
            BlockState state = packet.getBlockState();
            if (state == null) return;
            policy.onAuthoritativeBlockUpdate(packet.getPos().asLong(), Block.getId(state));
        }
        catch (Throwable ignored)
        {
            // Policy failures stay isolated from vanilla packet handling.
        }
    }

    public static void onSectionBlocksUpdate(ClientPacketListener listener,
        ClientboundSectionBlocksUpdatePacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null) return;
        try
        {
            packet.runUpdates((pos, state) ->
            {
                try
                {
                    if (state != null)
                        policy.onAuthoritativeBlockUpdate(pos.asLong(), Block.getId(state));
                }
                catch (Throwable ignored)
                {
                    // Per-block policy failures stay isolated.
                }
            });
        }
        catch (Throwable ignored)
        {
            // Policy failures stay isolated from vanilla packet handling.
        }
    }

    // ---------------------------------------------------------------------
    // Authoritative entity/status/equipment/removal/respawn/chunk lifecycle
    // ---------------------------------------------------------------------

    public static void onSetEntityData(ClientPacketListener listener, ClientboundSetEntityDataPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null || listener.getLevel() == null) return;
        try
        {
            Entity entity = listener.getLevel().getEntity(packet.id());
            if (!isRemotePlayer(entity)) return;
            boolean hasShared = false;
            boolean hasPose = false;
            boolean hasLiving = false;
            byte shared = 0;
            int poseId = 0;
            byte livingFlags = 0;
            for (var value : packet.packedItems())
            {
                if (value == null) continue;
                Object raw = value.value();
                if (value.id() == 0 && raw instanceof Byte flags)
                {
                    hasShared = true;
                    shared = flags;
                }
                else if (value.id() == 6 && raw instanceof Pose pose)
                {
                    hasPose = true;
                    poseId = pose.id();
                }
                else if (value.id() == 8 && raw instanceof Byte flags)
                {
                    hasLiving = true;
                    livingFlags = flags;
                }
            }
            if (hasLiving)
            {
                policy.onAuthoritativeLivingFlags(entity.getId(), livingFlags & 3);
            }
            if (hasShared || hasPose)
            {
                MovementState confirmed = policy.confirmedMovementState(entity.getId());
                int flags = confirmed != null ? confirmed.flags() : flagsFromEntity(entity);
                if (hasShared)
                {
                    flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SNEAKING,
                        (shared & (1 << 1)) != 0);
                    flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SPRINTING,
                        (shared & (1 << 3)) != 0);
                    flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SWIMMING,
                        (shared & (1 << 4)) != 0);
                    flags = setFlag(flags, PreviewElements.MovementElement.FLAG_ELYTRA,
                        (shared & (1 << 7)) != 0);
                }
                if (hasPose)
                {
                    Pose pose = poseById(poseId);
                    if (pose == Pose.CROUCHING)
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SNEAKING, true);
                    else if (pose == Pose.SWIMMING)
                    {
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SWIMMING, true);
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_ELYTRA, false);
                    }
                    else if (pose == Pose.FALL_FLYING)
                    {
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_ELYTRA, true);
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SWIMMING, false);
                    }
                    else if (pose == Pose.STANDING)
                    {
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SNEAKING, false);
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_SWIMMING, false);
                        flags = setFlag(flags, PreviewElements.MovementElement.FLAG_ELYTRA, false);
                    }
                }
                policy.onAuthoritativeMovementFlags(entity.getId(), flags);
            }
        }
        catch (Throwable ignored)
        {
            // Policy failures stay isolated from vanilla packet handling.
        }
    }

    public static void onSetEntityDataTail(ClientPacketListener listener,
        ClientboundSetEntityDataPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null || listener.getLevel() == null) return;
        try
        {
            Entity entity = listener.getLevel().getEntity(packet.id());
            if (!isRemotePlayer(entity)) return;
            policy.reapplyActiveMovementPose(entity.getId());
        }
        catch (Throwable ignored)
        {
            // Preview pose restoration must stay isolated from vanilla packet handling.
        }
    }

    private static Pose poseById(int id)
    {
        for (Pose pose : Pose.values())
        {
            if (pose.id() == id) return pose;
        }
        return null;
    }

    private static int flagsFromEntity(Entity entity)
    {
        int flags = 0;
        if (entity.onGround()) flags |= PreviewElements.MovementElement.FLAG_ON_GROUND;
        if (entity.isCrouching()) flags |= PreviewElements.MovementElement.FLAG_SNEAKING;
        if (entity.isSprinting()) flags |= PreviewElements.MovementElement.FLAG_SPRINTING;
        if (entity.isSwimming()) flags |= PreviewElements.MovementElement.FLAG_SWIMMING;
        if (entity instanceof LivingEntity living && living.isFallFlying())
            flags |= PreviewElements.MovementElement.FLAG_ELYTRA;
        return flags;
    }

    private static int setFlag(int flags, int bit, boolean value)
    {
        return value ? (flags | bit) : (flags & ~bit);
    }

    public static void onSetEquipment(ClientPacketListener listener, ClientboundSetEquipmentPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null || listener.getLevel() == null) return;
        try
        {
            Entity entity = listener.getLevel().getEntity(packet.getEntity());
            if (!isRemotePlayer(entity)) return;
            for (Pair<EquipmentSlot, ItemStack> pair : packet.getSlots())
            {
                EquipmentSlot slot = pair.getFirst();
                if (slot != EquipmentSlot.MAINHAND && slot != EquipmentSlot.OFFHAND) continue;
                ItemStack stack = pair.getSecond() == null ? ItemStack.EMPTY : pair.getSecond();
                var encoded = com.mmujtabamain.lmpmc.capture.mc.ItemStackSnapshots.encode(stack,
                    PreviewElements.EncodedStack.MAX_CONFIRMED_BYTES);
                if (encoded.truncated() || encoded.bytes().length() < 1) continue;
                Hand hand = slot == EquipmentSlot.MAINHAND ? Hand.MAIN_HAND : Hand.OFF_HAND;
                policy.onAuthoritativeHand(entity.getId(), hand, encoded.bytes().copy());
            }
        }
        catch (Throwable ignored)
        {
            // Policy failures stay isolated from vanilla packet handling.
        }
    }

    public static void onAddEntity(ClientPacketListener listener, net.minecraft.network.protocol.game.ClientboundAddEntityPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null) return;
        try
        {
            policy.onEntityRemoved(packet.getId());
        }
        catch (Throwable ignored)
        {
            // Isolated.
        }
    }

    public static void onRemoveEntities(ClientPacketListener listener, ClientboundRemoveEntitiesPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null) return;
        try
        {
            for (int id : packet.entityIds().toIntArray())
            {
                policy.onEntityRemoved(id);
            }
        }
        catch (Throwable ignored)
        {
            // Isolated.
        }
    }

    public static void onRespawn(ClientPacketListener listener, ClientboundRespawnPacket packet)
    {
        ClientLmp.onWorldChange();
    }

    public static void onForgetLevelChunk(ClientPacketListener listener,
        ClientboundForgetLevelChunkPacket packet)
    {
        PreviewPolicy policy = policy();
        if (policy == null) return;
        try
        {
            ChunkPos chunk = packet.pos();
            List<Long> unloaded = new ArrayList<>();
            for (Long blockPos : policy.previewedBlockPositions())
            {
                if (blockPos == null) continue;
                BlockPos pos = BlockPos.of(blockPos);
                if ((pos.getX() >> 4) == chunk.x() && (pos.getZ() >> 4) == chunk.z())
                    unloaded.add(blockPos);
            }
            if (!unloaded.isEmpty()) policy.onBlocksUnloaded(unloaded);
        }
        catch (Throwable ignored)
        {
            // Isolated.
        }
    }

    private record PositionPathAccess(net.minecraft.world.entity.PositionPath path) { }
}
