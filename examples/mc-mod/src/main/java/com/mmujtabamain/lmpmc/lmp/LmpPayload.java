package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.Objects;

/**
 * Minimal Minecraft custom-payload binding for LMP (docs/spec/lmp.md section 10.2).
 * <p>
 * Body layout: one channel byte (0..4) followed by one whole LMP record (4..1200 bytes). The payload carries bytes
 * only; protocol decoding/action handling and any sender/receiver live outside this branch. Registration is performed
 * for both play directions in the main entrypoint so both client and server capture see the typed payload instead of a
 * DiscardedPayload.
 */
public record LmpPayload(int channel, OwnedBytes record) implements CustomPacketPayload
{
    public static final String NAMESPACE = "lmp-netplay";
    public static final String PATH = "lmp";
    public static final Identifier ID = Identifier.fromNamespaceAndPath(NAMESPACE, PATH);
    public static final CustomPacketPayload.Type<LmpPayload> TYPE = new CustomPacketPayload.Type<>(ID);

    /** docs/spec/lmp.md section 3: PACKET_CEILING for a whole record. */
    public static final int PACKET_CEILING = 1200;
    /** Minimum valid record envelope: type + flags + body length. */
    public static final int MIN_RECORD_BYTES = 4;
    public static final int MIN_CHANNEL = 0;
    public static final int MAX_CHANNEL = 4;
    /** One channel byte plus the largest valid record. */
    public static final int MAX_BODY_BYTES = 1 + PACKET_CEILING;
    public static final int MIN_BODY_BYTES = 1 + MIN_RECORD_BYTES;

    public static final StreamCodec<RegistryFriendlyByteBuf, LmpPayload> STREAM_CODEC = //
            CustomPacketPayload.codec(LmpPayload::write, LmpPayload::decode);

    private static volatile boolean registered;

    public LmpPayload
    {
        validateChannel(channel);
        Objects.requireNonNull(record, "record");
        int length = record.length();
        if (length < MIN_RECORD_BYTES || length > PACKET_CEILING)
        {
            throw new IllegalArgumentException(
                    "LMP record length must be " + MIN_RECORD_BYTES + ".." + PACKET_CEILING
                    + ", got " + length);
        }
    }

    public LmpPayload(int channel, byte[] recordBytes)
    {
        this(channel, new OwnedBytes(recordBytes));
    }

    public int recordLength()
    {
        return record.length();
    }

    public byte[] recordBytes()
    {
        return record.copy();
    }

    /** Exact bounded payload body: channel byte followed by record bytes. */
    public OwnedBytes encodedBody()
    {
        byte[] recordCopy = record.copy();
        byte[] body = new byte[1 + recordCopy.length];
        body[0] = (byte) channel;
        System.arraycopy(recordCopy, 0, body, 1, recordCopy.length);
        return new OwnedBytes(body);
    }

    @Override
    public CustomPacketPayload.Type<LmpPayload> type()
    {
        return TYPE;
    }

    /** Registers the typed payload for both play directions exactly once. */
    public static void register()
    {
        if (registered) return;
        synchronized (LmpPayload.class)
        {
            if (registered) return;
            PayloadTypeRegistry.serverboundPlay().register(TYPE, STREAM_CODEC);
            PayloadTypeRegistry.clientboundPlay().register(TYPE, STREAM_CODEC);
            registered = true;
        }
    }

    private void write(FriendlyByteBuf buf)
    {
        buf.writeByte(channel);
        buf.writeBytes(record.copy());
    }

    private static LmpPayload decode(RegistryFriendlyByteBuf buf)
    {
        int bodyLength = buf.readableBytes();
        if (bodyLength < MIN_BODY_BYTES || bodyLength > MAX_BODY_BYTES)
        {
            throw new IllegalArgumentException(
                    "LMP payload body length must be " + MIN_BODY_BYTES + ".." + MAX_BODY_BYTES
                    + ", got " + bodyLength);
        }
        int channel = buf.readUnsignedByte();
        validateChannel(channel);
        int recordLength = buf.readableBytes();
        if (recordLength < MIN_RECORD_BYTES || recordLength > PACKET_CEILING)
        {
            throw new IllegalArgumentException(
                    "LMP record length must be " + MIN_RECORD_BYTES + ".." + PACKET_CEILING
                    + ", got " + recordLength);
        }
        byte[] record = new byte[recordLength];
        buf.readBytes(record);
        return new LmpPayload(channel, new OwnedBytes(record));
    }

    public static void validateChannel(int channel)
    {
        if (channel < MIN_CHANNEL || channel > MAX_CHANNEL)
        {
            throw new IllegalArgumentException(
                    "LMP channel must be " + MIN_CHANNEL + ".." + MAX_CHANNEL + ", got " + channel);
        }
    }
}
