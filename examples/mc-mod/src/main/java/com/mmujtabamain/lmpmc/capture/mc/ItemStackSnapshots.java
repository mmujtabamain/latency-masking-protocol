package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Objects;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;

/**
 * Bounded immutable encoding of optional item stacks using vanilla's optional stream codec.
 *
 * <p>Encoding happens synchronously on the hook/owner thread and copies bytes into OwnedBytes;
 * the source stack and buffer are never retained.</p>
 */
public final class ItemStackSnapshots
{
    public static final int MAX_HAND_STACK_BYTES = 60;

    private static final RegistryAccess REGISTRY_ACCESS =
        RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

    private ItemStackSnapshots() { }

    public record EncodedStack(OwnedBytes bytes, boolean truncated, int fullLength) { }

    /**
     * Encodes one stack and copies at most {@code maxBytes} into owned bytes, flagging any
     * truncation. Returns an empty byte array with {@code truncated=true} if encoding fails.
     */
    public static EncodedStack encode(ItemStack stack, int maxBytes)
    {
        Objects.requireNonNull(stack, "stack");
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes must be non-negative");
        ByteBuf raw = Unpooled.buffer();
        try
        {
            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(raw, REGISTRY_ACCESS);
            ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, stack);
            int readable = raw.readableBytes();
            int toCopy = Math.min(Math.max(readable, 0), maxBytes);
            byte[] bytes = new byte[toCopy];
            raw.readBytes(bytes);
            return new EncodedStack(new OwnedBytes(bytes), readable > toCopy, readable);
        }
        catch (Throwable ignored)
        {
            return new EncodedStack(OwnedBytes.EMPTY, true, 0);
        }
        finally
        {
            raw.release();
        }
    }

    /**
     * Encodes a hand stack for stream-4 publication: a stack whose encoding exceeds 60 bytes is
     * omitted (empty OwnedBytes) rather than truncated. An empty hand is the 1-byte encoding of
     * ItemStack.EMPTY.
     */
    public static OwnedBytes encodeForHandOrOmit(ItemStack stack)
    {
        if (stack == null) return OwnedBytes.EMPTY;
        EncodedStack encoded = encode(stack, MAX_HAND_STACK_BYTES);
        return encoded.truncated() ? OwnedBytes.EMPTY : encoded.bytes();
    }
}
