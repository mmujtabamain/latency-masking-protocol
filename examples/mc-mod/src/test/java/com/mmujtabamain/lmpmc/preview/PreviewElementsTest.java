package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.PreviewElements.BlockElement;
import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewElements.MovementElement;
import com.mmujtabamain.lmpmc.preview.PreviewElements.StatusElement;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class PreviewElementsTest
{
    @Test
    void streamLayoutsMatchPlanAndPayloadBounds()
    {
        assertTrue(PreviewElements.isCoveredStream(1));
        assertTrue(PreviewElements.isCoveredStream(3));
        assertTrue(PreviewElements.isCoveredStream(4));
        assertFalse(PreviewElements.isCoveredStream(2));
        assertFalse(PreviewElements.isCoveredStream(0));
        assertFalse(PreviewElements.isCoveredStream(5));

        assertEquals(40, PreviewElements.elementBytes(1));
        assertEquals(12, PreviewElements.elementBytes(3));
        assertEquals(123, PreviewElements.elementBytes(4));
        assertEquals(120, PreviewElements.maxPayloadBytes(1));
        assertEquals(36, PreviewElements.maxPayloadBytes(3));
        assertEquals(369, PreviewElements.maxPayloadBytes(4));
        assertThrows(IllegalArgumentException.class, () -> PreviewElements.elementBytes(2));
    }

    @Test
    void movementRoundTripsExactLayoutAndFlags()
    {
        MovementElement element = new MovementElement(
                1.5, 64.0, -2.25, 30.0F, -12.5F, 45.0F,
                MovementElement.FLAG_ON_GROUND | MovementElement.FLAG_SNEAKING
                | MovementElement.FLAG_SPRINTING | MovementElement.FLAG_SWIMMING
                | MovementElement.FLAG_ELYTRA
        );
        byte[] encoded = PreviewElements.encodeMovement(element);
        assertEquals(40, encoded.length);

        ByteBuffer buf = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN);
        assertEquals(1.5, buf.getDouble());
        assertEquals(64.0, buf.getDouble());
        assertEquals(-2.25, buf.getDouble());
        assertEquals(30.0F, buf.getFloat());
        assertEquals(-12.5F, buf.getFloat());
        assertEquals(45.0F, buf.getFloat());
        assertEquals(0x1F, Byte.toUnsignedInt(encoded[36]));
        assertEquals(0, encoded[37]);
        assertEquals(0, encoded[38]);
        assertEquals(0, encoded[39]);

        MovementElement decoded = PreviewElements.decodeMovement(encoded);
        assertEquals(element, decoded);
        assertTrue(decoded.onGround());
        assertTrue(decoded.sneaking());
        assertTrue(decoded.sprinting());
        assertTrue(decoded.swimming());
        assertTrue(decoded.elytra());
    }

    @Test
    void movementIgnoresTrailingBytesAndRejectsShortOrNonFinite()
    {
        byte[] encoded = PreviewElements.encodeMovement(
                new MovementElement(0.0, 0.0, 0.0, 0.0F, 0.0F, 0.0F, 0));
        byte[] longer = Arrays.copyOf(encoded, 48);
        Arrays.fill(longer, 40, longer.length, (byte) 0x55);
        assertEquals(
                new MovementElement(0.0, 0.0, 0.0, 0.0F, 0.0F, 0.0F, 0),
                PreviewElements.decodeMovement(longer)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeMovement(Arrays.copyOf(encoded, 39))
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeMovement(null)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new MovementElement(Double.NaN, 0, 0, 0, 0, 0, 0)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new MovementElement(0, Double.POSITIVE_INFINITY, 0, 0, 0, 0, 0)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new MovementElement(0, 0, 0, Float.NaN, 0, 0, 0)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new MovementElement(0, 0, 0, 0, Float.NEGATIVE_INFINITY, 0, 0)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new MovementElement(0, 0, 0, 0, 0, Float.NaN, 0)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new MovementElement(0, 0, 0, 0, 0, 0, 0x20)
        );
    }

    @Test
    void blockRoundTripsExactTwelveByteLayout()
    {
        BlockElement element = new BlockElement(0x0123456789ABCDEFL, 12345);
        byte[] encoded = PreviewElements.encodeBlock(element);
        assertEquals(12, encoded.length);
        ByteBuffer buf = ByteBuffer.wrap(encoded).order(ByteOrder.BIG_ENDIAN);
        assertEquals(0x0123456789ABCDEFL, buf.getLong());
        assertEquals(12345, buf.getInt());
        assertEquals(element, PreviewElements.decodeBlock(encoded));

        assertEquals(new BlockElement(0L, 0), PreviewElements.decodeBlock(new byte[12]));
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeBlock(new byte[11])
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeBlock(new byte[13])
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new BlockElement(1L, -1)
        );

        byte[] outOfRange = new byte[12];
        ByteBuffer bad = ByteBuffer.wrap(outOfRange).order(ByteOrder.BIG_ENDIAN);
        bad.putLong(1L);
        bad.putInt(0xFFFFFFFF);
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeBlock(outOfRange)
        );
    }

    @Test
    void statusRoundTripsExactLayoutAndEmptyStackIsPreviewable()
    {
        byte[] main = {1, 2, 3, 4};
        byte[] emptyStack = {0};
        StatusElement element = StatusElement.of(
                StatusElement.LIVING_FLAG_USING | StatusElement.LIVING_FLAG_OFFHAND_USING,
                main, emptyStack
        );
        byte[] encoded = PreviewElements.encodeStatus(element);
        assertEquals(123, encoded.length);
        assertEquals(3, Byte.toUnsignedInt(encoded[0]));
        assertEquals(4, Byte.toUnsignedInt(encoded[1]));
        assertArrayEquals(main, Arrays.copyOfRange(encoded, 2, 6));
        for (int i = 6; i < 62; i++)
        {
            assertEquals(0, encoded[i], "main-hand padding at " + i);
        }
        assertEquals(1, Byte.toUnsignedInt(encoded[62]));
        assertEquals(0, encoded[63]);
        for (int i = 64; i < 123; i++)
        {
            assertEquals(0, encoded[i], "off-hand padding at " + i);
        }

        StatusElement decoded = PreviewElements.decodeStatus(encoded);
        assertEquals(3, decoded.livingFlags());
        assertTrue(decoded.usingItem());
        assertTrue(decoded.offhandUsingItem());
        assertEquals(EncodedStack.ofPreview(main), decoded.mainHand());
        assertEquals(EncodedStack.ofPreview(emptyStack), decoded.offHand());
    }

    @Test
    void statusOverSixtyByteStackIsOmittedNeverTruncated()
    {
        byte[] oversized = new byte[61];
        Arrays.fill(oversized, (byte) 7);
        StatusElement element = StatusElement.of(1, oversized, new byte[]{0});
        assertNull(element.mainHand());
        assertEquals(EncodedStack.ofPreview(new byte[]{0}), element.offHand());

        byte[] encoded = PreviewElements.encodeStatus(element);
        assertEquals(0, Byte.toUnsignedInt(encoded[1]));
        for (int i = 2; i < 62; i++)
        {
            assertEquals(0, encoded[i]);
        }
        assertNull(PreviewElements.decodeStatus(encoded).mainHand());

        assertThrows(
                IllegalArgumentException.class,
                () -> EncodedStack.ofPreview(oversized)
        );
        assertEquals(61, EncodedStack.ofConfirmed(oversized).length());
    }

    @Test
    void statusDecodeRejectsBadLengthsAndReservedFields()
    {
        byte[] valid = PreviewElements.encodeStatus(
                StatusElement.of(0, new byte[]{1}, new byte[]{2}));
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeStatus(Arrays.copyOf(valid, 122))
        );
        byte[] trailing = Arrays.copyOf(valid, 124);
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeStatus(trailing)
        );

        byte[] oversizedLength = valid.clone();
        oversizedLength[1] = 61;
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeStatus(oversizedLength)
        );
        byte[] badOffLength = valid.clone();
        badOffLength[62] = 61;
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeStatus(badOffLength)
        );

        byte[] badFlags = valid.clone();
        badFlags[0] = 4;
        assertThrows(
                IllegalArgumentException.class,
                () -> PreviewElements.decodeStatus(badFlags)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> StatusElement.of(4, null, null)
        );

        byte[] omitted = PreviewElements.encodeStatus(StatusElement.of(0, null, null));
        StatusElement decoded = PreviewElements.decodeStatus(omitted);
        assertNull(decoded.mainHand());
        assertNull(decoded.offHand());
    }

    @Test
    void encodedStacksAreDefensiveAndValueEqual()
    {
        byte[] source = {1, 2, 3};
        EncodedStack stack = EncodedStack.ofPreview(source);
        source[0] = 99;
        assertArrayEquals(new byte[]{1, 2, 3}, stack.bytes());
        byte[] copy = stack.bytes();
        copy[1] = 88;
        assertArrayEquals(new byte[]{1, 2, 3}, stack.bytes());
        assertEquals(EncodedStack.ofPreview(new byte[]{1, 2, 3}), stack);
        assertEquals(EncodedStack.ofPreview(new byte[]{1, 2, 3}).hashCode(), stack.hashCode());
        assertNotEquals(EncodedStack.ofPreview(new byte[]{1, 2, 4}), stack);
        assertNotNull(stack.toString());
    }
}
