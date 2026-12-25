package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.preview.PacketId;
import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PacketVerdictTest
{
    @Test
    void roundTripsFullPacketIdentityAndVerdicts()
    {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try
        {
            for (int stream : new int[]{1, 3, 4})
                for (var digest : new OwnedBytes[]{OwnedBytes.EMPTY, new OwnedBytes(new byte[]{7}).digest()})
                {
                    var result = new PacketVerdict(new PacketId(319, stream, 1L << 40), digest);
                    PacketVerdict.CODEC.encode(buf, result);
                    assertEquals(result, PacketVerdict.CODEC.decode(buf));
                }
            assertEquals(0, buf.readableBytes());
        }
        finally
        {
            buf.release();
        }
    }
}
