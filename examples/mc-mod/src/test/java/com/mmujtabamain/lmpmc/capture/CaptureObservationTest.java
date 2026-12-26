package com.mmujtabamain.lmpmc.capture;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;

class CaptureObservationTest
{
    @Test
    void movementElementMatchesFortyByteBigEndianLayout()
    {
        CaptureObservation.Movement movement = new CaptureObservation.Movement(
                1.25, 64.0, -3.5,
                90.0F, -15.0F, 45.0F, true, true, false, false, true
        );
        assertEquals(CaptureObservation.MOVEMENT_STREAM, movement.streamId());
        assertEquals(1 | 2 | 16, movement.flags());
        byte[] bytes = movement.encodeElement();
        assertEquals(CaptureObservation.MOVEMENT_ELEMENT_BYTES, bytes.length);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        assertEquals(1.25, buffer.getDouble());
        assertEquals(64.0, buffer.getDouble());
        assertEquals(-3.5, buffer.getDouble());
        assertEquals(90.0F, buffer.getFloat());
        assertEquals(-15.0F, buffer.getFloat());
        assertEquals(45.0F, buffer.getFloat());
        assertEquals(1 | 2 | 16, buffer.get() & 0xFF);
        assertEquals(0, buffer.get() & 0xFF);
        assertEquals(0, buffer.getShort() & 0xFFFF);
        assertEquals(0, buffer.remaining());
    }

    @Test
    void movementRejectsNonFiniteValues()
    {
        assertThrows(
                IllegalArgumentException.class,
                () -> new CaptureObservation.Movement(
                        Double.NaN, 0, 0, 0, 0, 0, false, false, false,
                        false, false
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CaptureObservation.Movement(
                        0, 0, Double.POSITIVE_INFINITY, 0, 0, 0, false,
                        false, false, false, false
                )
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CaptureObservation.Movement(
                        0, 0, 0, Float.NEGATIVE_INFINITY, 0, 0, false,
                        false, false, false, false
                )
        );
    }

    @Test
    void statusElementMatches123ByteLayoutAndMasksFlags()
    {
        byte[] main = {1, 2, 3, 4};
        byte[] off = new byte[60];
        off[0] = 7;
        CaptureObservation.Status status =
                new CaptureObservation.Status(3, new OwnedBytes(main), new OwnedBytes(off));
        assertEquals(CaptureObservation.STATUS_STREAM, status.streamId());
        byte[] bytes = status.encodeElement();
        assertEquals(CaptureObservation.STATUS_ELEMENT_BYTES, bytes.length);
        assertEquals(3, bytes[0] & 0xFF);
        assertEquals(4, bytes[1] & 0xFF);
        assertArrayEquals(main, java.util.Arrays.copyOfRange(bytes, 2, 6));
        assertEquals(0, bytes[6]);
        assertEquals(60, bytes[62] & 0xFF);
        assertEquals(7, bytes[63]);
        assertEquals(0, bytes[122]);

        // Empty bytes represent an omitted hand; a one-byte zero stack is a valid empty stack.
        CaptureObservation.Status omitted = new CaptureObservation.Status(
                0, OwnedBytes.EMPTY,
                new OwnedBytes(new byte[]{0})
        );
        byte[] omittedBytes = omitted.encodeElement();
        assertEquals(0, omittedBytes[1]);
        assertEquals(1, omittedBytes[62] & 0xFF);
        assertEquals(0, omittedBytes[63]);

        assertThrows(
                IllegalArgumentException.class,
                () -> new CaptureObservation.Status(4, OwnedBytes.EMPTY, OwnedBytes.EMPTY)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CaptureObservation.Status(0, new OwnedBytes(new byte[61]), OwnedBytes.EMPTY)
        );
    }

    @Test
    void predictedBlockElementMatchesTwelveByteBigEndianLayout()
    {
        long pos = 0x0102030405060708L;
        CaptureObservation.PredictedBlock block =
                new CaptureObservation.PredictedBlock(pos, 0x11223344, 9);
        assertEquals(CaptureObservation.BLOCK_STREAM, block.streamId());
        byte[] bytes = block.encodeElement();
        assertEquals(CaptureObservation.BLOCK_ELEMENT_BYTES, bytes.length);
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        assertEquals(pos, buffer.getLong());
        assertEquals(0x11223344, buffer.getInt());
        assertThrows(
                IllegalArgumentException.class,
                () -> new CaptureObservation.PredictedBlock(pos, -1, 1)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new CaptureObservation.PredictedBlock(pos, 1, 0)
        );
    }
}
