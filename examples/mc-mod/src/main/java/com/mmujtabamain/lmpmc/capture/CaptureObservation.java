package com.mmujtabamain.lmpmc.capture;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Immutable client-generated preview elements produced by read-only local observers.
 *
 * <p>These are not packet snapshots: they are owned, bounded primitive/byte copies produced on
 * the client owner thread and handed to the owner-thread LMP sink. Element layouts follow the reduced client-preview
 * plan (stream 1 movement 40 bytes, stream 3 block state 12 bytes, stream 4 status 123 bytes) and never retain
 * Minecraft objects.</p>
 */
public sealed interface CaptureObservation
{
    int MOVEMENT_STREAM = 1;
    int BLOCK_STREAM = 3;
    int STATUS_STREAM = 4;

    int MOVEMENT_ELEMENT_BYTES = 40;
    int BLOCK_ELEMENT_BYTES = 12;
    int STATUS_ELEMENT_BYTES = 123;
    int MAX_HAND_STACK_BYTES = 60;

    int MOVEMENT_FLAG_ON_GROUND = 1;
    int MOVEMENT_FLAG_SNEAKING = 1 << 1;
    int MOVEMENT_FLAG_SPRINTING = 1 << 2;
    int MOVEMENT_FLAG_SWIMMING = 1 << 3;
    int MOVEMENT_FLAG_ELYTRA = 1 << 4;

    int LIVING_FLAG_USING_ITEM = 1;
    int LIVING_FLAG_OFFHAND_USING = 1 << 1;
    int LIVING_FLAG_MASK = LIVING_FLAG_USING_ITEM | LIVING_FLAG_OFFHAND_USING;

    int streamId();

    /** Fixed-size big-endian element bytes for stream publication. */
    byte[] encodeElement();

    record Movement(double x, double y, double z, float yRot, float xRot, float headYaw,
                    boolean onGround, boolean sneaking, boolean sprinting, boolean swimming, boolean fallFlying)
            implements CaptureObservation
    {
        public Movement
        {
            requireFinite(x, "x");
            requireFinite(y, "y");
            requireFinite(z, "z");
            requireFinite(yRot, "yRot");
            requireFinite(xRot, "xRot");
            requireFinite(headYaw, "headYaw");
        }

        public int flags()
        {
            int flags = 0;
            if (onGround) flags |= MOVEMENT_FLAG_ON_GROUND;
            if (sneaking) flags |= MOVEMENT_FLAG_SNEAKING;
            if (sprinting) flags |= MOVEMENT_FLAG_SPRINTING;
            if (swimming) flags |= MOVEMENT_FLAG_SWIMMING;
            if (fallFlying) flags |= MOVEMENT_FLAG_ELYTRA;
            return flags;
        }

        @Override
        public int streamId()
        {
            return MOVEMENT_STREAM;
        }

        @Override
        public byte[] encodeElement()
        {
            ByteBuffer buffer = ByteBuffer.allocate(MOVEMENT_ELEMENT_BYTES);
            buffer.putDouble(x);
            buffer.putDouble(y);
            buffer.putDouble(z);
            buffer.putFloat(yRot);
            buffer.putFloat(xRot);
            buffer.putFloat(headYaw);
            buffer.put((byte) flags());
            buffer.put((byte) 0);
            buffer.putShort((short) 0);
            return buffer.array();
        }

        private static void requireFinite(double value, String name)
        {
            if (!Double.isFinite(value))
                throw new IllegalArgumentException(name + " must be finite");
        }

        private static void requireFinite(float value, String name)
        {
            if (!Float.isFinite(value))
                throw new IllegalArgumentException(name + " must be finite");
        }
    }

    /** Discrete player events use a tagged status element. Each occurrence gets its own ID. */
    enum Action implements CaptureObservation
    {
        SNEAK(0x80), STAND(0x81), PUNCH(0x82), USE_MAIN(0x83), USE_OFF(0x84);

        private final int tag;

        Action(int tag) { this.tag = tag; }

        public boolean pose() { return this == SNEAK || this == STAND; }

        @Override
        public int streamId() { return STATUS_STREAM; }

        @Override
        public byte[] encodeElement()
        {
            byte[] bytes = new byte[STATUS_ELEMENT_BYTES];
            bytes[0] = (byte) tag;
            return bytes;
        }

        public static Action decode(byte[] bytes)
        {
            if (bytes.length != STATUS_ELEMENT_BYTES || bytes[0] >= 0) return null;
            for (int i = 1; i < bytes.length; i++)
                if (bytes[i] != 0) throw new IllegalArgumentException("Nonzero action padding");
            for (Action action : values())
                if (action.tag == Byte.toUnsignedInt(bytes[0])) return action;
            throw new IllegalArgumentException("Unknown action tag");
        }
    }

    record Status(int livingFlags, OwnedBytes mainHand, OwnedBytes offHand)
            implements CaptureObservation
    {
        public Status
        {
            if ((livingFlags & ~LIVING_FLAG_MASK) != 0)
                throw new IllegalArgumentException("livingFlags contains unsupported bits: " + livingFlags);
            Objects.requireNonNull(mainHand, "mainHand");
            Objects.requireNonNull(offHand, "offHand");
            if (mainHand.length() > MAX_HAND_STACK_BYTES)
                throw new IllegalArgumentException("mainHand encoding exceeds " + MAX_HAND_STACK_BYTES);
            if (offHand.length() > MAX_HAND_STACK_BYTES)
                throw new IllegalArgumentException("offHand encoding exceeds " + MAX_HAND_STACK_BYTES);
        }

        @Override
        public int streamId()
        {
            return STATUS_STREAM;
        }

        @Override
        public byte[] encodeElement()
        {
            byte[] element = new byte[STATUS_ELEMENT_BYTES];
            element[0] = (byte) (livingFlags & LIVING_FLAG_MASK);
            byte[] main = mainHand.copy();
            element[1] = (byte) main.length;
            System.arraycopy(main, 0, element, 2, main.length);
            byte[] off = offHand.copy();
            element[62] = (byte) off.length;
            System.arraycopy(off, 0, element, 63, off.length);
            return element;
        }
    }

    record PredictedBlock(long blockPos, int blockStateId, int sequence) implements CaptureObservation
    {
        public PredictedBlock
        {
            if (blockStateId < 0) throw new IllegalArgumentException("blockStateId must be non-negative");
            if (sequence <= 0) throw new IllegalArgumentException("sequence must be positive");
        }

        @Override
        public int streamId()
        {
            return BLOCK_STREAM;
        }

        @Override
        public byte[] encodeElement()
        {
            ByteBuffer buffer = ByteBuffer.allocate(BLOCK_ELEMENT_BYTES);
            buffer.putLong(blockPos);
            buffer.putInt(blockStateId);
            return buffer.array();
        }
    }
}
