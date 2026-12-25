package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.preview.PreviewElements.MovementElement;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MovementResultTest
{
    @Test
    void roundTripsPublisherFullSequenceAndServerPose()
    {
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
        try
        {
            var result = new MovementResult(319, 1L << 40,
                    new MovementElement(-2.25, 64, 7, 90, -15, 91, 3));
            MovementResult.CODEC.encode(buf, result);
            assertEquals(result, MovementResult.CODEC.decode(buf));
            assertEquals(0, buf.readableBytes());
        }
        finally
        {
            buf.release();
        }
    }
}
