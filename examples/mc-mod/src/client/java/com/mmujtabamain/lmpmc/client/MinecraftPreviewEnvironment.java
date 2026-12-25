package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.capture.mc.ItemStackSnapshots;
import com.mmujtabamain.lmpmc.capture.CaptureObservation.Action;
import com.mmujtabamain.lmpmc.client.mixin.EntityAccessor;
import com.mmujtabamain.lmpmc.client.mixin.LivingEntityAccessor;
import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewElements.Hand;
import com.mmujtabamain.lmpmc.preview.PreviewElements.MovementElement;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Minecraft client adapter for the pure {@code PreviewPolicy}. All methods run on the client owner thread.
 * Authoritative/restore movement and block/status writes use direct vanilla paths with no tween or smoothing; preview
 * movement uses vanilla's own remote-player interpolation handler so walking animation and tick-to-render interpolation
 * stay natural. No neighbor shape updates, redstone, sounds, particles, block events, block entities or local-player
 * writes.
 */
final class MinecraftPreviewEnvironment implements PreviewEnvironment
{
    private final Minecraft minecraft;

    MinecraftPreviewEnvironment(Minecraft minecraft)
    {
        this.minecraft = minecraft;
    }

    @Override
    public int localPlayerEntityId()
    {
        return minecraft.player == null ? -1 : minecraft.player.getId();
    }

    private Player remotePlayer(int entityId)
    {
        ClientLevel level = minecraft.level;
        if (level == null || minecraft.player == null) return null;
        if (entityId == minecraft.player.getId()) return null;
        Entity entity = level.getEntity(entityId);
        if (!(entity instanceof Player player)) return null;
        if (player.isLocalPlayer() || player == minecraft.player || player.isRemoved()) return null;
        if (player.level() != level) return null;
        return player;
    }

    @Override
    public boolean isPublisherInCurrentLevel(int publisherId)
    {
        return remotePlayer(publisherId) != null;
    }

    @Override
    public int resolveRemotePlayerEntity(int publisherId)
    {
        Player player = remotePlayer(publisherId);
        return player == null ? -1 : player.getId();
    }

    @Override
    public boolean isBlockLoaded(long blockPos)
    {
        ClientLevel level = minecraft.level;
        if (level == null) return false;
        BlockPos pos = BlockPos.of(blockPos);
        return level.isInWorldBounds(pos) && level.isLoaded(pos) && level.hasChunkAt(pos);
    }

    @Override
    public boolean isValidBlockStateId(int stateId)
    {
        return stateId >= 0 && Block.BLOCK_STATE_REGISTRY.contains(stateId);
    }

    @Override
    public boolean isBlockEntityState(int stateId)
    {
        if (!isValidBlockStateId(stateId)) return false;
        BlockState state = Block.stateById(stateId);
        return state == null || state.hasBlockEntity();
    }

    @Override
    public boolean isValidEncodedStack(byte[] encodedStack)
    {
        if (encodedStack == null || encodedStack.length < 1
            || encodedStack.length > EncodedStack.MAX_CONFIRMED_BYTES)
        {
            return false;
        }
        try
        {
            decodeStack(encodedStack);
            return true;
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    @Override
    public MovementState confirmedMovement(int entityId)
    {
        Player player = remotePlayer(entityId);
        if (player == null) return null;
        int flags = 0;
        if (player.onGround()) flags |= MovementElement.FLAG_ON_GROUND;
        if (player.isCrouching()) flags |= MovementElement.FLAG_SNEAKING;
        if (player.isSprinting()) flags |= MovementElement.FLAG_SPRINTING;
        if (player.isSwimming()) flags |= MovementElement.FLAG_SWIMMING;
        if (player.isFallFlying()) flags |= MovementElement.FLAG_ELYTRA;
        return new MovementState(
                player.getX(), player.getY(), player.getZ(), player.getYRot(),
                player.getXRot(), player.getYHeadRot(), flags
        );
    }

    @Override
    public StatusState confirmedStatus(int entityId)
    {
        Player player = remotePlayer(entityId);
        if (player == null) return null;
        int livingFlags = 0;
        if (player.isUsingItem())
        {
            livingFlags |= 1;
            if (player.getUsedItemHand() == InteractionHand.OFF_HAND) livingFlags |= 2;
        }
        ItemStack main = player.getMainHandItem();
        ItemStack off = player.getOffhandItem();
        EncodedStack mainEncoded = encodeConfirmed(main);
        EncodedStack offEncoded = encodeConfirmed(off);
        if (mainEncoded == null || offEncoded == null) return null;
        return new StatusState(livingFlags, mainEncoded, offEncoded);
    }

    private static EncodedStack encodeConfirmed(ItemStack stack)
    {
        if (stack == null) return null;
        ItemStackSnapshots.EncodedStack encoded =
                ItemStackSnapshots.encode(stack, EncodedStack.MAX_CONFIRMED_BYTES);
        if (encoded.truncated() || encoded.bytes().length() < 1
            || encoded.bytes().length() > EncodedStack.MAX_CONFIRMED_BYTES)
        {
            return null;
        }
        return EncodedStack.ofConfirmed(encoded.bytes().copy());
    }

    @Override
    public int confirmedBlockState(long blockPos)
    {
        ClientLevel level = minecraft.level;
        if (level == null || !isBlockLoaded(blockPos)) return -1;
        BlockPos pos = BlockPos.of(blockPos);
        return Block.getId(level.getBlockState(pos));
    }

    @Override
    public void applySneaking(int entityId, boolean sneaking)
    {
        Player player = requireRemotePlayer(entityId);
        ((EntityAccessor) (Object) player).lmp$setSharedFlag(1, sneaking);
        if (player.getPose() == Pose.STANDING || player.getPose() == Pose.CROUCHING)
            player.setPose(sneaking ? Pose.CROUCHING : Pose.STANDING);
    }

    private final java.util.Map<Player, LivingEntity.SwingDescription> swings = new java.util.WeakHashMap<>();

    @Override
    public void swing(int entityId, Action action)
    {
        Player player = requireRemotePlayer(entityId);
        if (action == null)
        {
            // Don't cancel a later vanilla animation or restart an expired one.
            var predicted = swings.remove(player);
            if (predicted != null && player.getCurrentSwing() == predicted)
                ((LivingEntityAccessor) (Object) player).lmp$setSwingState(new LivingEntity.SwingState());
            return;
        }
        InteractionHand hand = action == Action.USE_OFF ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        var stack = player.getItemInHand(hand);
        var animation = action == Action.PUNCH ? stack.getAttackAnimation() : stack.getInteractAnimation();
        if (player.swing(hand, animation, false)) swings.put(player, player.getCurrentSwing());
        else swings.remove(player);
    }

    @Override
    public void applyMovementDirect(int entityId, MovementState state)
    {
        Player player = requireRemotePlayer(entityId);
        applyMovementPreview(player, state);
    }

    @Override
    public void applyMovementPoseDirect(int entityId, MovementState state)
    {
        Player player = requireRemotePlayer(entityId);
        if (state == null) throw new IllegalArgumentException("null movement state");
        player.setOnGround(state.onGround());
        applyPoseFlags(player, state);
    }

    @Override
    public void restoreMovementDirect(int entityId, MovementState confirmedState)
    {
        Player player = requireRemotePlayer(entityId);
        applyMovementSnapped(player, confirmedState);
    }

    @Override
    public void applyMovementAuthoritativeDirect(int entityId, MovementState authoritativeState)
    {
        Player player = requireRemotePlayer(entityId);
        applyMovementSnapped(player, authoritativeState);
        // Authoritative movement is a direct snap: old position/rotation/head snap together.
        player.setOldPosAndRot();
    }

    private Player requireRemotePlayer(int entityId)
    {
        Player player = remotePlayer(entityId);
        if (player == null) throw new IllegalStateException("preview target is not a remote player");
        return player;
    }

    /**
     * Preview movement goes through the player's vanilla interpolation handler exactly like a vanilla remote movement
     * packet: no snap, queued steps advance on the entity tick, render interpolation uses old/new position and
     * rotation, and RemotePlayer's tick sees a nonzero displacement so the walk animation/body turn run normally.
     */
    private static void applyMovementPreview(Player player, MovementState state)
    {
        if (state == null) throw new IllegalArgumentException("null movement state");
        if (player.position().distanceToSqr(state.x(), state.y(), state.z()) > 4096.0)
        {
            applyMovementSnapped(player, state);
            return;
        }
        player.moveOrInterpolateTo(
                new Vec3(state.x(), state.y(), state.z()), state.yRot(),
                state.xRot()
        );
        player.lerpHeadTo(state.headYaw());
        player.setOnGround(state.onGround());
        applyPoseFlags(player, state);
    }

    /**
     * Direct/authoritative/restore movement: cancel vanilla interpolation and snap position, body rotation, old
     * position and head rotation together so no tween or smoothing occurs.
     */
    private static void applyMovementSnapped(Player player, MovementState state)
    {
        if (state == null) throw new IllegalArgumentException("null movement state");
        player.getInterpolation().cancel();
        player.snapTo(state.x(), state.y(), state.z(), state.yRot(), state.xRot());
        player.setYHeadRot(state.headYaw());
        player.yHeadRotO = state.headYaw();
        ((LivingEntityAccessor) (Object) player).lmp$setLerpHeadSteps(0);
        player.setOnGround(state.onGround());
        applyPoseFlags(player, state);
        player.setOldPosAndRot();
    }

    private static void applyPoseFlags(Player player, MovementState state)
    {
        boolean sneaking = (state.flags() & MovementElement.FLAG_SNEAKING) != 0;
        boolean sprinting = (state.flags() & MovementElement.FLAG_SPRINTING) != 0;
        boolean swimming = (state.flags() & MovementElement.FLAG_SWIMMING) != 0;
        boolean elytra = (state.flags() & MovementElement.FLAG_ELYTRA) != 0;
        EntityAccessor accessor = (EntityAccessor) (Object) player;
        accessor.lmp$setSharedFlag(1, sneaking);
        accessor.lmp$setSharedFlag(3, sprinting);
        accessor.lmp$setSharedFlag(4, swimming);
        accessor.lmp$setSharedFlag(7, elytra);
        Pose pose = elytra ? Pose.FALL_FLYING
                           : swimming ? Pose.SWIMMING
                                      : sneaking ? Pose.CROUCHING
                                                 : Pose.STANDING;
        player.setPose(pose);
    }

    @Override
    public void applyLivingFlagsDirect(int entityId, int livingFlags)
    {
        Player player = requireRemotePlayer(entityId);
        applyLivingFlags(player, livingFlags);
    }

    @Override
    public void restoreLivingFlagsDirect(int entityId, int confirmedLivingFlags)
    {
        Player player = requireRemotePlayer(entityId);
        applyLivingFlags(player, confirmedLivingFlags);
    }

    private static void applyLivingFlags(LivingEntity living, int livingFlags)
    {
        if (livingFlags < 0 || (livingFlags & ~3) != 0)
            throw new IllegalArgumentException("invalid living flags " + livingFlags);
        LivingEntityAccessor accessor = (LivingEntityAccessor) (Object) living;
        accessor.lmp$setLivingEntityFlag(1, (livingFlags & 1) != 0);
        accessor.lmp$setLivingEntityFlag(2, (livingFlags & 2) != 0);
    }

    @Override
    public void applyHandDirect(int entityId, Hand hand, byte[] encodedStack)
    {
        Player player = requireRemotePlayer(entityId);
        applyHand(player, hand, encodedStack);
    }

    @Override
    public void restoreHandDirect(int entityId, Hand hand, byte[] confirmedEncodedStack)
    {
        Player player = requireRemotePlayer(entityId);
        applyHand(player, hand, confirmedEncodedStack);
    }

    private void applyHand(Player player, Hand hand, byte[] encodedStack)
    {
        if (hand == null) throw new IllegalArgumentException("null hand");
        ItemStack stack = decodeStack(encodedStack);
        EquipmentSlot slot = hand == Hand.MAIN_HAND ? EquipmentSlot.MAINHAND
                                                    : EquipmentSlot.OFFHAND;
        player.setItemSlot(slot, stack);
    }

    private ItemStack decodeStack(byte[] encodedStack)
    {
        if (encodedStack == null || encodedStack.length < 1
            || encodedStack.length > EncodedStack.MAX_CONFIRMED_BYTES)
        {
            throw new IllegalArgumentException("invalid encoded stack length");
        }
        ClientLevel level = minecraft.level;
        if (level == null) throw new IllegalStateException("no client level for stack decode");
        ByteBuf raw = Unpooled.wrappedBuffer(encodedStack);
        try
        {
            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(raw, level.registryAccess());
            ItemStack stack = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
            if (buf.readableBytes() != 0)
                throw new IllegalArgumentException("trailing stack bytes");
            return stack;
        }
        finally
        {
            raw.release();
        }
    }

    @Override
    public void applyBlockDirect(long blockPos, int stateId)
    {
        applyLiteralBlock(blockPos, stateId);
    }

    @Override
    public void restoreBlockDirect(long blockPos, int confirmedStateId)
    {
        applyLiteralBlock(blockPos, confirmedStateId);
    }

    private void applyLiteralBlock(long blockPos, int stateId)
    {
        ClientLevel level = minecraft.level;
        if (level == null) throw new IllegalStateException("no client level");
        if (!isBlockLoaded(blockPos)) throw new IllegalStateException("unloaded preview block");
        if (!isValidBlockStateId(stateId)) throw new IllegalArgumentException("invalid block state id " + stateId);
        BlockState state = Block.stateById(stateId);
        if (state == null || state.hasBlockEntity()) throw new IllegalStateException("block-entity preview excluded");
        BlockPos pos = BlockPos.of(blockPos);
        ClientLevelLiteralSetter setter = (ClientLevelLiteralSetter) (Object) level;
        if (setter.lmp$isPredicting()) throw new IllegalStateException("vanilla prediction active");
        if (Block.getId(level.getBlockState(pos)) == stateId) return;
        setter.lmp$setLiteralBlock(pos, state);
    }
}
