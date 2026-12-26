package com.mmujtabamain.lmpmc.lmp;

import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServerDelayPayloadTest
{
    @Test
    void typeIdIsModLocalServerDelayStatus()
    {
        assertEquals("lmp-mc:server-delay", ServerDelayPayload.ID.toString());
        assertEquals(ServerDelayPayload.ID, ServerDelayPayload.TYPE.id());
    }

    @Test
    void streamCodecRoundTripsDelayValues()
    {
        for (int value : new int[]{0, 125, 2000})
        {
            RegistryFriendlyByteBuf encoded =
                    new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
            try
            {
                ServerDelayPayload.STREAM_CODEC.encode(
                        encoded,
                        new ServerDelayPayload(value)
                );
                ServerDelayPayload decoded = ServerDelayPayload.STREAM_CODEC.decode(encoded);
                assertEquals(value, decoded.processingDelayMs());
                assertEquals(0, encoded.readableBytes());
            }
            finally
            {
                encoded.release();
            }
        }
    }

    @Test
    void constructorAndDecoderRejectOutOfRangeValues()
    {
        assertThrows(IllegalArgumentException.class, () -> new ServerDelayPayload(-1));
        assertThrows(IllegalArgumentException.class, () -> new ServerDelayPayload(2001));

        RegistryFriendlyByteBuf bad = new RegistryFriendlyByteBuf(
                Unpooled.buffer(),
                RegistryAccess.EMPTY
        );
        try
        {
            bad.writeVarInt(2001);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ServerDelayPayload.STREAM_CODEC.decode(bad)
            );
        }
        finally
        {
            bad.release();
        }
    }
}
