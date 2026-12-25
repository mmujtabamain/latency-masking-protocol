package com.mmujtabamain.lmpmc.preview;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

/**
 * Wire layout helpers for the reduced client-preview streams.
 *
 * <p>Pure Java and Minecraft-free: later Minecraft adapters translate their registry/state/stack
 * types to and from these bounded value objects. All returned byte arrays are defensive copies.
 */
public final class PreviewElements
{
    public static final int STREAM_MOVEMENT = 1;
    public static final int STREAM_BLOCK = 3;
    public static final int STREAM_STATUS = 4;

    public static final int MOVEMENT_BYTES = 40;
    public static final int BLOCK_BYTES = 12;
    public static final int STATUS_BYTES = 123;

    /** Existing COVERED redundancy bound: three elements per payload. */
    public static final int COVERED_REDUNDANCY = 3;

    private PreviewElements()
    {
    }

    public static boolean isCoveredStream(int stream)
    {
        return stream == STREAM_MOVEMENT || stream == STREAM_BLOCK || stream == STREAM_STATUS;
    }

    public static int elementBytes(int stream)
    {
        return switch (stream)
        {
            case STREAM_MOVEMENT -> MOVEMENT_BYTES;
            case STREAM_BLOCK -> BLOCK_BYTES;
            case STREAM_STATUS -> STATUS_BYTES;
            default -> throw new IllegalArgumentException("unsupported preview stream " + stream);
        };
    }

    public static int maxPayloadBytes(int stream)
    {
        return COVERED_REDUNDANCY * elementBytes(stream);
    }

    // ---------------------------------------------------------------------
    // Stream 1: movement
    // ---------------------------------------------------------------------

    public record MovementElement(double x, double y, double z, float yRot, float xRot,
                                  float headYaw, int flags)
    {
        public static final int FLAG_ON_GROUND = 1;
        public static final int FLAG_SNEAKING = 2;
        public static final int FLAG_SPRINTING = 4;
        public static final int FLAG_SWIMMING = 8;
        public static final int FLAG_ELYTRA = 16;
        public static final int FLAG_MASK = 0x1F;

        public MovementElement
        {
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            requireFinite(yRot, "yRot");
            requireFinite(xRot, "xRot");
            requireFinite(headYaw, "headYaw");
            if ((flags & ~FLAG_MASK) != 0)
            {
                throw new IllegalArgumentException(
                        "movement flags contain reserved bits: " + Integer.toHexString(flags));
            }
        }

        public boolean onGround()
        {
            return (flags & FLAG_ON_GROUND) != 0;
        }

        public boolean sneaking()
        {
            return (flags & FLAG_SNEAKING) != 0;
        }

        public boolean sprinting()
        {
            return (flags & FLAG_SPRINTING) != 0;
        }

        public boolean swimming()
        {
            return (flags & FLAG_SWIMMING) != 0;
        }

        public boolean elytra()
        {
            return (flags & FLAG_ELYTRA) != 0;
        }
    }

    public static byte[] encodeMovement(MovementElement element)
    {
        Objects.requireNonNull(element, "element");
        ByteBuffer buf = ByteBuffer.allocate(MOVEMENT_BYTES).order(ByteOrder.BIG_ENDIAN);
        buf.putDouble(element.x());
        buf.putDouble(element.y());
        buf.putDouble(element.z());
        buf.putFloat(element.yRot());
        buf.putFloat(element.xRot());
        buf.putFloat(element.headYaw());
        buf.put((byte) element.flags());
        buf.put((byte) 0); // reserved (older arm-swing byte), zero
        buf.putShort((short) 0); // reserved u16, zero
        return buf.array();
    }

    /**
     * Decodes stream 1. Per docs/spec/lmp.md section 10.3 and the preview plan, shorter elements and non-finite values
     * are rejected and bytes after offset 40 are ignored.
     */
    public static MovementElement decodeMovement(byte[] bytes)
    {
        if (bytes == null || bytes.length < MOVEMENT_BYTES)
        {
            throw new IllegalArgumentException(
                    "movement element must be at least " + MOVEMENT_BYTES + " bytes, got "
                    + (bytes == null ? -1 : bytes.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes, 0, MOVEMENT_BYTES).order(ByteOrder.BIG_ENDIAN);
        double x = buf.getDouble();
        double y = buf.getDouble();
        double z = buf.getDouble();
        float yRot = buf.getFloat();
        float xRot = buf.getFloat();
        float headYaw = buf.getFloat();
        int flags = Byte.toUnsignedInt(buf.get());
        return new MovementElement(x, y, z, yRot, xRot, headYaw, flags);
    }

    // ---------------------------------------------------------------------
    // Stream 3: one literal block state
    // ---------------------------------------------------------------------

    public record BlockElement(long blockPos, int stateId)
    {
        public BlockElement
        {
            if (stateId < 0)
            {
                throw new IllegalArgumentException(
                        "block state id out of range: " + Integer.toUnsignedString(stateId));
            }
        }
    }

    public static byte[] encodeBlock(BlockElement element)
    {
        Objects.requireNonNull(element, "element");
        ByteBuffer buf = ByteBuffer.allocate(BLOCK_BYTES).order(ByteOrder.BIG_ENDIAN);
        buf.putLong(element.blockPos());
        buf.putInt(element.stateId());
        return buf.array();
    }

    public static BlockElement decodeBlock(byte[] bytes)
    {
        if (bytes == null || bytes.length != BLOCK_BYTES)
        {
            throw new IllegalArgumentException(
                    "block element must be exactly " + BLOCK_BYTES + " bytes, got "
                    + (bytes == null ? -1 : bytes.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        long blockPos = buf.getLong();
        int stateId = buf.getInt();
        if (stateId < 0)
        {
            throw new IllegalArgumentException(
                    "block state id out of range: " + Integer.toUnsignedString(stateId));
        }
        return new BlockElement(blockPos, stateId);
    }

    // ---------------------------------------------------------------------
    // Stream 4: player status (living flags + bounded main/off-hand stacks)
    // ---------------------------------------------------------------------

    public enum Hand
    {
        MAIN_HAND,
        OFF_HAND
    }

    /**
     * Immutable bounded stack payload. Preview stacks are 1..60 bytes; confirmed/authoritative stacks are copied up to
     * a defensive upper bound so restored vanilla stacks remain intact.
     */
    public static final class EncodedStack
    {
        public static final int MAX_PREVIEW_BYTES = 60;
        public static final int MAX_CONFIRMED_BYTES = 4096;

        private final byte[] bytes;

        private EncodedStack(byte[] copy)
        {
            this.bytes = copy;
        }

        public static EncodedStack ofPreview(byte[] bytes)
        {
            if (bytes == null || bytes.length < 1 || bytes.length > MAX_PREVIEW_BYTES)
            {
                throw new IllegalArgumentException(
                        "preview stack must be 1.." + MAX_PREVIEW_BYTES + " bytes, got "
                        + (bytes == null ? -1 : bytes.length));
            }
            return new EncodedStack(bytes.clone());
        }

        public static EncodedStack ofConfirmed(byte[] bytes)
        {
            if (bytes == null || bytes.length < 1 || bytes.length > MAX_CONFIRMED_BYTES)
            {
                throw new IllegalArgumentException(
                        "confirmed stack must be 1.." + MAX_CONFIRMED_BYTES + " bytes, got "
                        + (bytes == null ? -1 : bytes.length));
            }
            return new EncodedStack(bytes.clone());
        }

        public int length()
        {
            return bytes.length;
        }

        public byte[] bytes()
        {
            return bytes.clone();
        }

        @Override
        public boolean equals(Object other)
        {
            return other instanceof EncodedStack stack && Arrays.equals(bytes, stack.bytes);
        }

        @Override
        public int hashCode()
        {
            return Arrays.hashCode(bytes);
        }

        @Override
        public String toString()
        {
            return "EncodedStack[length=" + bytes.length + "]";
        }
    }

    public static final class StatusElement
    {
        public static final int LIVING_FLAG_USING = 1;
        public static final int LIVING_FLAG_OFFHAND_USING = 2;
        public static final int LIVING_FLAG_MASK = 0x03;

        private final int livingFlags;
        private final EncodedStack mainHand;
        private final EncodedStack offHand;

        private StatusElement(int livingFlags, EncodedStack mainHand, EncodedStack offHand)
        {
            validateLivingFlags(livingFlags);
            if (mainHand != null && mainHand.length() > EncodedStack.MAX_PREVIEW_BYTES)
            {
                throw new IllegalArgumentException("main-hand preview stack exceeds 60 bytes");
            }
            if (offHand != null && offHand.length() > EncodedStack.MAX_PREVIEW_BYTES)
            {
                throw new IllegalArgumentException("off-hand preview stack exceeds 60 bytes");
            }
            this.livingFlags = livingFlags;
            this.mainHand = mainHand;
            this.offHand = offHand;
        }

        /**
         * Builds an element from raw encoded stacks. A stack longer than 60 bytes (or an empty / absent byte array) is
         * omitted for that hand, never truncated.
         */
        public static StatusElement of(int livingFlags, byte[] mainHandBytes, byte[] offHandBytes)
        {
            return new StatusElement(
                    livingFlags, previewOrOmit(mainHandBytes),
                    previewOrOmit(offHandBytes)
            );
        }

        public static StatusElement ofStacks(int livingFlags, EncodedStack mainHand,
                                             EncodedStack offHand)
        {
            return new StatusElement(livingFlags, mainHand, offHand);
        }

        public int livingFlags()
        {
            return livingFlags;
        }

        public boolean usingItem()
        {
            return (livingFlags & LIVING_FLAG_USING) != 0;
        }

        public boolean offhandUsingItem()
        {
            return (livingFlags & LIVING_FLAG_OFFHAND_USING) != 0;
        }

        /** Null means the hand is omitted (length 0): keep the confirmed/vanilla stack. */
        public EncodedStack mainHand()
        {
            return mainHand;
        }

        /** Null means the hand is omitted (length 0): keep the confirmed/vanilla stack. */
        public EncodedStack offHand()
        {
            return offHand;
        }

        public EncodedStack hand(Hand hand)
        {
            return hand == Hand.MAIN_HAND ? mainHand : offHand;
        }

        private static EncodedStack previewOrOmit(byte[] bytes)
        {
            if (bytes == null || bytes.length == 0 || bytes.length > EncodedStack.MAX_PREVIEW_BYTES)
            {
                return null;
            }
            return EncodedStack.ofPreview(bytes);
        }
    }

    public static byte[] encodeStatus(StatusElement element)
    {
        Objects.requireNonNull(element, "element");
        ByteBuffer buf = ByteBuffer.allocate(STATUS_BYTES).order(ByteOrder.BIG_ENDIAN);
        buf.put((byte) element.livingFlags());
        writeStackSlot(buf, element.mainHand());
        writeStackSlot(buf, element.offHand());
        return buf.array();
    }

    private static void writeStackSlot(ByteBuffer buf, EncodedStack stack)
    {
        if (stack == null)
        {
            buf.put((byte) 0);
            for (int i = 0; i < EncodedStack.MAX_PREVIEW_BYTES; i++)
            {
                buf.put((byte) 0);
            }
            return;
        }
        byte[] bytes = stack.bytes();
        buf.put((byte) bytes.length);
        buf.put(bytes);
        for (int i = bytes.length; i < EncodedStack.MAX_PREVIEW_BYTES; i++)
        {
            buf.put((byte) 0);
        }
    }

    public static StatusElement decodeStatus(byte[] bytes)
    {
        if (bytes == null || bytes.length != STATUS_BYTES)
        {
            throw new IllegalArgumentException(
                    "status element must be exactly " + STATUS_BYTES + " bytes, got "
                    + (bytes == null ? -1 : bytes.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        int livingFlags = Byte.toUnsignedInt(buf.get());
        validateLivingFlags(livingFlags);
        EncodedStack main = readStackSlot(buf);
        EncodedStack off = readStackSlot(buf);
        return new StatusElement(livingFlags, main, off);
    }

    private static EncodedStack readStackSlot(ByteBuffer buf)
    {
        int length = Byte.toUnsignedInt(buf.get());
        if (length > EncodedStack.MAX_PREVIEW_BYTES)
        {
            throw new IllegalArgumentException(
                    "preview stack length must be 0.." + EncodedStack.MAX_PREVIEW_BYTES + ", got "
                    + length);
        }
        byte[] payload = new byte[EncodedStack.MAX_PREVIEW_BYTES];
        buf.get(payload);
        if (length == 0)
        {
            return null;
        }
        return EncodedStack.ofPreview(Arrays.copyOf(payload, length));
    }

    private static void validateLivingFlags(int livingFlags)
    {
        if (livingFlags < 0 || (livingFlags & ~StatusElement.LIVING_FLAG_MASK) != 0)
        {
            throw new IllegalArgumentException(
                    "living flags contain reserved bits: " + Integer.toHexString(livingFlags));
        }
    }

    private static void requireFinite(double value, String name)
    {
        if (!Double.isFinite(value))
        {
            throw new IllegalArgumentException(name + " is not finite: " + value);
        }
    }

    private static void requireFinite(float value, String name)
    {
        if (!Float.isFinite(value))
        {
            throw new IllegalArgumentException(name + " is not finite: " + value);
        }
    }
}
