package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.config.ServerSettings;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Server-to-client status payload carrying the live server processing delay for the HUD.
 *
 * <p>This is mod-local diagnostics/status, not an LMP protocol record: the server sends it to
 * players with the mod on join and whenever {@code processingDelayMs} changes.</p>
 */
public record ServerDelayPayload(int processingDelayMs) implements CustomPacketPayload
{
    public static final int MIN_DELAY_MS = ServerSettings.MIN_DELAY_MS;
    public static final int MAX_DELAY_MS = ServerSettings.MAX_DELAY_MS;
    public static final Identifier ID = Identifier.fromNamespaceAndPath("lmp-mc", "server-delay");
    public static final CustomPacketPayload.Type<ServerDelayPayload> TYPE =
            new CustomPacketPayload.Type<>(ID);

    public static final StreamCodec<RegistryFriendlyByteBuf, ServerDelayPayload> STREAM_CODEC =
            CustomPacketPayload.codec(ServerDelayPayload::write, ServerDelayPayload::decode);

    private static volatile boolean registered;

    public ServerDelayPayload
    {
        if (processingDelayMs < MIN_DELAY_MS || processingDelayMs > MAX_DELAY_MS)
        {
            throw new IllegalArgumentException(
                    "processingDelayMs must be " + MIN_DELAY_MS + ".." + MAX_DELAY_MS + ", got "
                    + processingDelayMs);
        }
    }

    private static void write(ServerDelayPayload payload, RegistryFriendlyByteBuf buf)
    {
        buf.writeVarInt(payload.processingDelayMs);
    }

    private static ServerDelayPayload decode(RegistryFriendlyByteBuf buf)
    {
        int value = buf.readVarInt();
        if (value < MIN_DELAY_MS || value > MAX_DELAY_MS)
        {
            throw new IllegalArgumentException(
                    "processingDelayMs must be " + MIN_DELAY_MS + ".." + MAX_DELAY_MS + ", got "
                    + value);
        }
        return new ServerDelayPayload(value);
    }

    @Override
    public CustomPacketPayload.Type<ServerDelayPayload> type()
    {
        return TYPE;
    }

    /** Registers the clientbound play payload once per JVM. */
    public static void register()
    {
        if (registered) return;
        synchronized (ServerDelayPayload.class)
        {
            if (registered) return;
            PayloadTypeRegistry.clientboundPlay().register(TYPE, STREAM_CODEC);
            registered = true;
        }
    }
}
