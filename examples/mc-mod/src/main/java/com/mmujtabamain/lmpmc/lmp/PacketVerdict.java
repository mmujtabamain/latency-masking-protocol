package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.preview.PacketId;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Empty digest rejects the action. A success binds the ID to the exact bytes the server checked. */
public record PacketVerdict(PacketId id, OwnedBytes digest) implements CustomPacketPayload
{
    public static final Type<PacketVerdict> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath("lmp-mc", "verdict"));

    public PacketVerdict
    {
        if (!digest.isEmpty() && digest.length() != 32) throw new IllegalArgumentException("Invalid digest");
    }

    static final StreamCodec<RegistryFriendlyByteBuf, PacketVerdict> CODEC =
            CustomPacketPayload.codec((result, buf) ->
            {
                buf.writeVarInt(result.id.publisher());
                buf.writeByte(result.id.stream());
                buf.writeVarLong(result.id.sequence());
                buf.writeByteArray(result.digest.copy());
            }, buf -> new PacketVerdict(
                    new PacketId(buf.readVarInt(), buf.readUnsignedByte(), buf.readVarLong()),
                    new OwnedBytes(buf.readByteArray(32))));

    private static boolean registered;

    public static synchronized void register()
    {
        if (registered) return;
        PayloadTypeRegistry.clientboundPlay().register(TYPE, CODEC);
        registered = true;
    }

    @Override
    public Type<PacketVerdict> type() { return TYPE; }
}
