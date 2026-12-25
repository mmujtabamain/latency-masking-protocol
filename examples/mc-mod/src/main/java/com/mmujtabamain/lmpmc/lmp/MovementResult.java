package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.preview.PreviewElements;
import com.mmujtabamain.lmpmc.preview.PreviewElements.MovementElement;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/** Vanilla's resulting pose through a publisher's movement sequence, including rejected moves. */
public record MovementResult(int publisher, long sequence, MovementElement pose) implements CustomPacketPayload
{
    public static final Type<MovementResult> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath("lmp-mc", "movement-result"));

    static final StreamCodec<RegistryFriendlyByteBuf, MovementResult> CODEC =
        CustomPacketPayload.codec((result, buf) ->
        {
            buf.writeVarInt(result.publisher);
            buf.writeVarLong(result.sequence);
            buf.writeBytes(PreviewElements.encodeMovement(result.pose));
        }, buf ->
        {
            int publisher = buf.readVarInt();
            long sequence = buf.readVarLong();
            byte[] bytes = new byte[PreviewElements.MOVEMENT_BYTES];
            buf.readBytes(bytes);
            return new MovementResult(publisher, sequence, PreviewElements.decodeMovement(bytes));
        });

    private static boolean registered;

    public static synchronized void register()
    {
        if (registered) return;
        PayloadTypeRegistry.clientboundPlay().register(TYPE, CODEC);
        registered = true;
    }

    @Override
    public Type<MovementResult> type()
    {
        return TYPE;
    }
}
