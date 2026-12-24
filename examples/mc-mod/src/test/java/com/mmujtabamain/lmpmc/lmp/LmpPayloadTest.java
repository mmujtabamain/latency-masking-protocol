package com.mmujtabamain.lmpmc.lmp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.netty.buffer.Unpooled;
import java.util.Arrays;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

class LmpPayloadTest
{
    @Test
    void typeIdMatchesMinecraftBinding()
    {
        assertEquals("lmp-netplay:lmp", LmpPayload.ID.toString());
        assertEquals(LmpPayload.ID, LmpPayload.TYPE.id());
        assertEquals("lmp-netplay:lmp", new LmpPayload(0, new byte[] { 1, 0, 0, 0 }).type().id().toString());
    }

    @Test
    void streamCodecRoundTripsChannelAndRecordBytesExactly()
    {
        byte[] record = new byte[LmpPayload.PACKET_CEILING];
        for (int i = 0; i < record.length; i++) record[i] = (byte) (i * 31 + 7);
        LmpPayload payload = new LmpPayload(4, record);

        RegistryFriendlyByteBuf encoded = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try
        {
            LmpPayload.STREAM_CODEC.encode(encoded, payload);
            assertEquals(1 + record.length, encoded.readableBytes());
            byte[] body = new byte[encoded.readableBytes()];
            encoded.readBytes(body);
            assertEquals(4, body[0] & 0xFF);
            assertArrayEquals(record, Arrays.copyOfRange(body, 1, body.length));
        }
        finally
        {
            encoded.release();
        }

        RegistryFriendlyByteBuf input = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try
        {
            input.writeByte(4);
            input.writeBytes(record);
            LmpPayload decoded = LmpPayload.STREAM_CODEC.decode(input);
            assertEquals(4, decoded.channel());
            assertEquals(LmpPayload.PACKET_CEILING, decoded.recordLength());
            assertEquals(payload, decoded);
            assertArrayEquals(record, decoded.recordBytes());
            assertArrayEquals(record, decoded.record().copy());
        }
        finally
        {
            input.release();
        }
    }

    @Test
    void constructorAndDecoderRejectInvalidChannelAndBoundsSafely()
    {
        byte[] minRecord = { 1, 0, 0, 0 };
        assertThrows(IllegalArgumentException.class, () -> new LmpPayload(-1, minRecord));
        assertThrows(IllegalArgumentException.class, () -> new LmpPayload(5, minRecord));
        assertThrows(IllegalArgumentException.class, () -> new LmpPayload(0, new byte[] { 1, 0, 0 }));
        assertThrows(IllegalArgumentException.class,
            () -> new LmpPayload(0, new byte[LmpPayload.PACKET_CEILING + 1]));

        // Body shorter than channel + minimum record.
        assertDecodeRejected(buf -> buf.writeBytes(new byte[] { 0, 1, 0, 0 }));
        // Body longer than channel + packet ceiling.
        assertDecodeRejected(buf -> {
            buf.writeByte(0);
            buf.writeBytes(new byte[LmpPayload.PACKET_CEILING + 1]);
        });
        // Unknown channel value.
        assertDecodeRejected(buf -> {
            buf.writeByte(5);
            buf.writeBytes(minRecord);
        });

        // Exact minimum and maximum bounds are accepted.
        assertEquals(4, decodeRaw(new byte[] { 0, 1, 0, 0, 0 }).recordLength());
        byte[] maxRecord = new byte[LmpPayload.PACKET_CEILING];
        maxRecord[0] = 1;
        assertEquals(LmpPayload.PACKET_CEILING, decodeRaw(withChannel(4, maxRecord)).recordLength());
    }

    @Test
    void payloadBodyAndCopiesDoNotExposeMutableBackingStorage()
    {
        byte[] source = { 1, 2, 3, 4, 5 };
        LmpPayload payload = new LmpPayload(2, source);
        source[0] = 99;

        byte[] record = payload.recordBytes();
        assertArrayEquals(new byte[] { 1, 2, 3, 4, 5 }, record);
        record[1] = 88;
        assertArrayEquals(new byte[] { 1, 2, 3, 4, 5 }, payload.recordBytes());

        byte[] body = payload.encodedBody().copy();
        assertEquals(2, body[0]);
        assertArrayEquals(new byte[] { 1, 2, 3, 4, 5 }, Arrays.copyOfRange(body, 1, body.length));
        body[0] = 4;
        assertEquals(2, payload.encodedBody().byteAt(0));
    }

    private static LmpPayload decodeRaw(byte[] body)
    {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try
        {
            buf.writeBytes(body);
            return LmpPayload.STREAM_CODEC.decode(buf);
        }
        finally
        {
            buf.release();
        }
    }

    private static void assertDecodeRejected(java.util.function.Consumer<RegistryFriendlyByteBuf> writer)
    {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try
        {
            writer.accept(buf);
            assertThrows(IllegalArgumentException.class, () -> LmpPayload.STREAM_CODEC.decode(buf));
        }
        finally
        {
            buf.release();
        }
    }

    private static byte[] withChannel(int channel, byte[] record)
    {
        byte[] body = new byte[1 + record.length];
        body[0] = (byte) channel;
        System.arraycopy(record, 0, body, 1, record.length);
        return body;
    }
}
