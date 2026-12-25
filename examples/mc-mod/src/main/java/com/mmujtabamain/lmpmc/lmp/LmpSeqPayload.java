package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.Objects;

/**
 * Minimal Minecraft custom-payload binding for upstream LMP sequence markers ({@code lmp-netplay:seq}).
 *
 * <p>Body layout: stream id (u8) | sequence (varlong) | element length (varint, 1..127) |
 * element bytes. The payload carries bounded bytes and primitives; the decoded wire body is kept verbatim in
 * {@link #encodedBody()} so capture copies exact bytes without generic re-encoding. Decoding and policy stay outside
 * this capture branch.</p>
 */
public record LmpSeqPayload(int streamId, long sequence, OwnedBytes element,
                            OwnedBytes encodedBody) implements CustomPacketPayload
{
    public static final String NAMESPACE = "lmp-netplay";
    public static final String PATH = "seq";
    public static final Identifier ID = Identifier.fromNamespaceAndPath(NAMESPACE, PATH);
    public static final CustomPacketPayload.Type<LmpSeqPayload> TYPE =
            new CustomPacketPayload.Type<>(ID);

    public static final int MIN_STREAM_ID = 0;
    public static final int MAX_STREAM_ID = 255;
    public static final int MIN_ELEMENT_BYTES = 1;
    public static final int MAX_ELEMENT_BYTES = 127;
    /** 1 byte stream + up to 10 byte varlong + 1 byte length + up to 127 element bytes. */
    public static final int MAX_BODY_BYTES = 1 + 10 + 1 + MAX_ELEMENT_BYTES;

    public static final StreamCodec<RegistryFriendlyByteBuf, LmpSeqPayload> STREAM_CODEC =
            CustomPacketPayload.codec((payload, buf) -> payload.write(buf), LmpSeqPayload::decode);

    private static volatile boolean registered;

    public LmpSeqPayload(int streamId, long sequence, OwnedBytes element)
    {
        this(streamId, sequence, element, encodeBody(streamId, sequence, element));
    }

    public LmpSeqPayload(int streamId, long sequence, byte[] elementBytes)
    {
        this(streamId, sequence, new OwnedBytes(elementBytes));
    }

    public LmpSeqPayload
    {
        if (streamId < MIN_STREAM_ID || streamId > MAX_STREAM_ID)
            throw new IllegalArgumentException(
                    "LMP seq stream id must be " + MIN_STREAM_ID + ".." + MAX_STREAM_ID + ", got "
                    + streamId);
        Objects.requireNonNull(element, "element");
        if (element.length() < MIN_ELEMENT_BYTES || element.length() > MAX_ELEMENT_BYTES)
            throw new IllegalArgumentException(
                    "LMP seq element length must be " + MIN_ELEMENT_BYTES + ".." + MAX_ELEMENT_BYTES
                    + ", got " + element.length());
        Objects.requireNonNull(encodedBody, "encodedBody");
        if (encodedBody.length() < 1 + 1 + 1 + MIN_ELEMENT_BYTES
            || encodedBody.length() > MAX_BODY_BYTES)
            throw new IllegalArgumentException(
                    "LMP seq body length must be 4.." + MAX_BODY_BYTES + ", got "
                    + encodedBody.length());
    }

    public int elementLength()
    {
        return element.length();
    }

    public byte[] elementBytes()
    {
        return element.copy();
    }

    @Override
    public CustomPacketPayload.Type<LmpSeqPayload> type()
    {
        return TYPE;
    }

    /** Registers the typed seq payload for both play directions exactly once. */
    public static void register()
    {
        if (registered) return;
        synchronized (LmpSeqPayload.class)
        {
            if (registered) return;
            PayloadTypeRegistry.serverboundPlay().register(TYPE, STREAM_CODEC);
            PayloadTypeRegistry.clientboundPlay().register(TYPE, STREAM_CODEC);
            registered = true;
        }
    }

    public static LmpSeqPayload decode(RegistryFriendlyByteBuf buf)
    {
        int bodyLength = buf.readableBytes();
        if (bodyLength < 1 + 1 + 1 + MIN_ELEMENT_BYTES || bodyLength > MAX_BODY_BYTES)
            throw new IllegalArgumentException(
                    "LMP seq payload body length must be 4.." + MAX_BODY_BYTES + ", got " + bodyLength);
        byte[] rawBody = new byte[bodyLength];
        buf.getBytes(buf.readerIndex(), rawBody);
        int streamId = buf.readUnsignedByte();
        if (streamId < MIN_STREAM_ID || streamId > MAX_STREAM_ID)
            throw new IllegalArgumentException("invalid LMP seq stream id " + streamId);
        long sequence = buf.readVarLong();
        int elementLength = buf.readVarInt();
        if (elementLength < MIN_ELEMENT_BYTES || elementLength > MAX_ELEMENT_BYTES)
            throw new IllegalArgumentException(
                    "LMP seq element length must be " + MIN_ELEMENT_BYTES + ".." + MAX_ELEMENT_BYTES
                    + ", got " + elementLength);
        if (buf.readableBytes() != elementLength)
            throw new IllegalArgumentException(
                    "LMP seq element length " + elementLength + " does not match remaining "
                    + buf.readableBytes() + " bytes");
        byte[] element = new byte[elementLength];
        buf.readBytes(element);
        return new LmpSeqPayload(
                streamId, sequence, new OwnedBytes(element),
                new OwnedBytes(rawBody)
        );
    }

    private static OwnedBytes encodeBody(int streamId, long sequence, OwnedBytes element)
    {
        if (streamId < MIN_STREAM_ID || streamId > MAX_STREAM_ID)
            throw new IllegalArgumentException(
                    "LMP seq stream id must be " + MIN_STREAM_ID + ".." + MAX_STREAM_ID + ", got "
                    + streamId);
        Objects.requireNonNull(element, "element");
        if (element.length() < MIN_ELEMENT_BYTES || element.length() > MAX_ELEMENT_BYTES)
            throw new IllegalArgumentException(
                    "LMP seq element length must be " + MIN_ELEMENT_BYTES + ".." + MAX_ELEMENT_BYTES
                    + ", got " + element.length());
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try
        {
            buf.writeByte(streamId);
            buf.writeVarLong(sequence);
            buf.writeVarInt(element.length());
            buf.writeBytes(element.copy());
            int length = buf.readableBytes();
            if (length > MAX_BODY_BYTES)
                throw new IllegalStateException("LMP seq body exceeds " + MAX_BODY_BYTES);
            byte[] body = new byte[length];
            buf.readBytes(body);
            return new OwnedBytes(body);
        }
        finally
        {
            buf.release();
        }
    }

    private void write(FriendlyByteBuf buf)
    {
        buf.writeBytes(encodedBody.copy());
    }
}
