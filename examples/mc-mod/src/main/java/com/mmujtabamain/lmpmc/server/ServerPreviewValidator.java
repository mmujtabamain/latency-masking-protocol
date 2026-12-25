package com.mmujtabamain.lmpmc.server;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.capture.CaptureObservation.Action;
import com.mmujtabamain.lmpmc.capture.mc.ItemStackSnapshots;
import com.mmujtabamain.lmpmc.lmp.LmpSeqPayload;
import com.mmujtabamain.lmpmc.lmp.PacketVerdict;
import com.mmujtabamain.lmpmc.preview.PacketId;
import com.mmujtabamain.lmpmc.preview.PreviewElements;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

import java.util.Arrays;

/** Read only the outcome of vanilla processing. A marker never performs an action on the server. */
final class ServerPreviewValidator
{
    static PacketVerdict check(ServerPlayer player, LmpSeqPayload marker)
    {
        PacketId id = new PacketId(player.getId(), marker.streamId(), marker.sequence());
        try
        {
            byte[] bytes = marker.elementBytes();
            boolean valid = bytes.length == PreviewElements.elementBytes(id.stream()) && switch (id.stream())
            {
                case PreviewElements.STREAM_MOVEMENT -> movement(player, PreviewElements.decodeMovement(bytes));
                case PreviewElements.STREAM_BLOCK -> block(player, PreviewElements.decodeBlock(bytes));
                case PreviewElements.STREAM_STATUS ->
                {
                    Action action = Action.decode(bytes);
                    yield action == null ? status(player, PreviewElements.decodeStatus(bytes)) : action(player, action);
                }
                default -> false;
            };
            if (valid) return new PacketVerdict(id, marker.element().digest());
        }
        catch (IllegalArgumentException invalid)
        {
            // A malformed element has a valid ID but cannot confirm a preview.
        }
        return new PacketVerdict(id, OwnedBytes.EMPTY);
    }

    private static boolean movement(ServerPlayer player, PreviewElements.MovementElement move)
    {
        var state = new CaptureObservation.Movement(
                player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(),
                player.getYRot(), player.onGround(), player.isShiftKeyDown(), player.isSprinting(),
                player.isSwimming(), player.isFallFlying());
        return Math.abs(state.x() - move.x()) < 0.001 && Math.abs(state.y() - move.y()) < 0.001
                && Math.abs(state.z() - move.z()) < 0.001 && state.flags() == move.flags()
                && close(state.yRot(), move.yRot()) && close(state.xRot(), move.xRot())
                && close(state.headYaw(), move.headYaw());
    }

    private static boolean close(float a, float b)
    {
        return Math.abs(Math.IEEEremainder((double) a - b, 360)) < 2;
    }

    private static boolean block(ServerPlayer player, PreviewElements.BlockElement block)
    {
        BlockPos pos = BlockPos.of(block.blockPos());
        var level = player.level();
        if (!pos.closerThan(player.blockPosition(), 8) || !level.isInWorldBounds(pos)
                || !level.hasChunkAt(pos)) return false;
        var state = level.getBlockState(pos);
        return !state.hasBlockEntity() && Block.getId(state) == block.stateId();
    }

    private static boolean action(ServerPlayer player, Action action)
    {
        if (action.pose()) return player.isShiftKeyDown() == (action == Action.SNEAK);
        var swing = ((SwingOutcome) player.connection).lmp$takeSwing();
        InteractionHand hand = action == Action.USE_OFF ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        return swing != null && swing.hand() == hand;
    }

    private static boolean status(ServerPlayer player, PreviewElements.StatusElement status)
    {
        int flags = !player.isUsingItem() ? 0 : player.getUsedItemHand() == InteractionHand.OFF_HAND ? 3 : 1;
        return flags == status.livingFlags() && hand(player.getMainHandItem(), status.mainHand())
                && hand(player.getOffhandItem(), status.offHand());
    }

    private static boolean hand(ItemStack actual, PreviewElements.EncodedStack expected)
    {
        return expected == null || Arrays.equals(ItemStackSnapshots.encodeForHandOrOmit(actual).copy(), expected.bytes());
    }
}
