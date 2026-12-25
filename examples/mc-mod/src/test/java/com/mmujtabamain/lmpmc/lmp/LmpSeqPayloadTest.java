package com.mmujtabamain.lmpmc.lmp;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class LmpSeqPayloadTest
{
    @Test
    void typeIdMatchesMinecraftBinding()
    {
        assertEquals("lmp-netplay:seq", LmpSeqPayload.ID.toString());
        assertEquals(LmpSeqPayload.ID, LmpSeqPayload.TYPE.id());
        assertEquals(
                "lmp-netplay:seq",
                new LmpSeqPayload(1, 5L, new byte[]{1}).type().id().toString()
        );
    }

    @Test
    void streamCodecRoundTripsStreamSequenceElementAndExactBody()
    {
        byte[] element = new byte[LmpSeqPayload.MAX_ELEMENT_BYTES];
        for (int i = 0; i < element.length; i++) element[i] = (byte) (i * 7 + 3);
        LmpSeqPayload payload = new LmpSeqPayload(3, 0x123456789L, element);
        byte[] expected = payload.encodedBody().copy();

        RegistryFriendlyByteBuf encoded = new RegistryFriendlyByteBuf(
                Unpooled.buffer(),
                RegistryAccess.EMPTY
        );
        try
        {
            LmpSeqPayload.STREAM_CODEC.encode(encoded, payload);
            assertEquals(expected.length, encoded.readableBytes());
            byte[] body = new byte[encoded.readableBytes()];
            encoded.readBytes(body);
            assertArrayEquals(expected, body);
        }
        finally
        {
            encoded.release();
        }

        RegistryFriendlyByteBuf input = new RegistryFriendlyByteBuf(
                Unpooled.buffer(),
                RegistryAccess.EMPTY
        );
        try
        {
            input.writeBytes(expected);
            LmpSeqPayload decoded = LmpSeqPayload.STREAM_CODEC.decode(input);
            assertEquals(3, decoded.streamId());
            assertEquals(0x123456789L, decoded.sequence());
            assertEquals(element.length, decoded.elementLength());
            assertArrayEquals(element, decoded.elementBytes());
            assertArrayEquals(expected, decoded.encodedBody().copy());
            assertEquals(payload, decoded);
        }
        finally
        {
            input.release();
        }
    }

    @Test
    void decodedNonCanonicalBodyIsPreservedForExactCapture()
    {
        byte[] element = {9, 8, 7};
        byte[] raw = new byte[]{1, (byte) 0x82, (byte) 0x00, 3, 9, 8, 7};
        RegistryFriendlyByteBuf input = new RegistryFriendlyByteBuf(
                Unpooled.buffer(),
                RegistryAccess.EMPTY
        );
        try
        {
            input.writeBytes(raw);
            LmpSeqPayload decoded = LmpSeqPayload.STREAM_CODEC.decode(input);
            assertEquals(1, decoded.streamId());
            assertEquals(2L, decoded.sequence());
            assertArrayEquals(element, decoded.elementBytes());
            assertArrayEquals(raw, decoded.encodedBody().copy());
        }
        finally
        {
            input.release();
        }
    }

    @Test
    void validatesBoundsAndRejectsMalformedBodies()
    {
        assertThrows(
                IllegalArgumentException.class,
                () -> new LmpSeqPayload(-1, 1L, new byte[]{1})
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new LmpSeqPayload(256, 1L, new byte[]{1})
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new LmpSeqPayload(1, 1L, new byte[0])
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> new LmpSeqPayload(1, 1L, new byte[LmpSeqPayload.MAX_ELEMENT_BYTES + 1])
        );

        // Below minimum body (stream + sequence + length + 1 element byte = 4).
        assertDecodeRejected(buf -> buf.writeBytes(new byte[]{1, 1, 1}));
        // Element length mismatch/trailing byte.
        assertDecodeRejected(buf -> {
            buf.writeByte(1);
            buf.writeVarLong(2L);
            buf.writeVarInt(1);
            buf.writeByte(9);
            buf.writeByte(9);
        });
        // Zero element length.
        assertDecodeRejected(buf -> {
            buf.writeByte(1);
            buf.writeVarLong(2L);
            buf.writeVarInt(0);
        });
        // Oversized or non-canonical/oversized element count.
        assertDecodeRejected(buf -> {
            buf.writeByte(1);
            buf.writeVarLong(2L);
            buf.writeVarInt(128);
        });
        // Body over maximum.
        assertDecodeRejected(buf -> {
            byte[] huge = new byte[LmpSeqPayload.MAX_BODY_BYTES + 1];
            Arrays.fill(huge, (byte) 1);
            buf.writeBytes(huge);
        });
    }

    private static void assertDecodeRejected(
            java.util.function.Consumer<RegistryFriendlyByteBuf> writer)
    {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(
                Unpooled.buffer(),
                RegistryAccess.EMPTY
        );
        try
        {
            writer.accept(buf);
            assertThrows(IllegalArgumentException.class, () -> LmpSeqPayload.STREAM_CODEC.decode(buf));
        }
        finally
        {
            buf.release();
        }
    }
}
