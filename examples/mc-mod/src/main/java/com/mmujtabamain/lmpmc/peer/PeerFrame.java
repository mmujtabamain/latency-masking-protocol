package com.mmujtabamain.lmpmc.peer;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable, bounded peer-link frame: one channel byte plus one opaque LMP record.
 * <p>
 * Construction validates the channel and record bounds and defensively owns the bytes. No backing array,
 * {@code ByteBuf} or packet reference is retained.
 */
public final class PeerFrame
{
    public static final int PEER_VERSION = PeerProtocol.PEER_VERSION;
    public static final int PACKET_CEILING = PeerProtocol.PACKET_CEILING;
    public static final int MIN_RECORD_BYTES = PeerProtocol.MIN_RECORD_BYTES;
    public static final int MAX_RECORD_BYTES = PeerProtocol.MAX_RECORD_BYTES;
    public static final int MIN_CHANNEL = PeerProtocol.MIN_CHANNEL;
    public static final int MAX_CHANNEL = PeerProtocol.MAX_CHANNEL;
    public static final int MIN_FRAME_BYTES = PeerProtocol.MIN_FRAME_BYTES;
    public static final int MAX_FRAME_BYTES = PeerProtocol.MAX_FRAME_BYTES;

    private final int channel;
    private final OwnedBytes record;

    public PeerFrame(int channel, byte[] record)
    {
        this(channel, new OwnedBytes(Objects.requireNonNull(record, "record")));
    }

    public PeerFrame(int channel, OwnedBytes record)
    {
        validateChannel(channel);
        Objects.requireNonNull(record, "record");
        validateRecordLength(record.length());
        this.channel = channel;
        this.record = record;
    }

    public int channel()
    {
        return channel;
    }

    public int recordLength()
    {
        return record.length();
    }

    public OwnedBytes record()
    {
        return record;
    }

    public byte[] recordBytes()
    {
        return record.copy();
    }

    /** Size of the unframed channel+record body; the varint-21 prefix is added on the wire. */
    public int encodedLength()
    {
        return 1 + record.length();
    }

    public byte[] encodedBytes()
    {
        byte[] recordBytes = record.copy();
        byte[] encoded = new byte[1 + recordBytes.length];
        encoded[0] = (byte) channel;
        System.arraycopy(recordBytes, 0, encoded, 1, recordBytes.length);
        return encoded;
    }

    /** Decodes one unframed channel+record body, validating bounds and copying the record. */
    public static PeerFrame decode(byte[] encoded)
    {
        Objects.requireNonNull(encoded, "encoded");
        if (!PeerProtocol.isValidFrameLength(encoded.length))
        {
            throw new IllegalArgumentException(
                    "peer frame length must be " + MIN_FRAME_BYTES + ".." + MAX_FRAME_BYTES
                    + ", got " + encoded.length);
        }
        int channel = encoded[0] & 0xFF;
        validateChannel(channel);
        return new PeerFrame(channel, Arrays.copyOfRange(encoded, 1, encoded.length));
    }

    public static void validateChannel(int channel)
    {
        if (!PeerProtocol.isValidChannel(channel))
        {
            throw new IllegalArgumentException(
                    "peer channel must be " + MIN_CHANNEL + ".." + MAX_CHANNEL + ", got " + channel);
        }
    }

    public static void validateRecordLength(int length)
    {
        if (!PeerProtocol.isValidRecordLength(length))
        {
            throw new IllegalArgumentException(
                    "LMP record length must be " + MIN_RECORD_BYTES + ".." + PACKET_CEILING
                    + ", got " + length);
        }
    }

    @Override
    public boolean equals(Object other)
    {
        return this == other
               || (other instanceof PeerFrame frame
                   && channel == frame.channel && record.equals(frame.record));
    }

    @Override
    public int hashCode()
    {
        return 31 * channel + record.hashCode();
    }

    @Override
    public String toString()
    {
        return "PeerFrame[channel=" + channel + ", recordLength=" + record.length() + "]";
    }
}
