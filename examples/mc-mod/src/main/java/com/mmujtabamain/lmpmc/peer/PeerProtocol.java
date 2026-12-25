package com.mmujtabamain.lmpmc.peer;

/**
 * Wire constants for direct peer links (docs/spec/lmp.md section 10.2).
 * <p>
 * A peer TCP connection uses Minecraft's varint-21 frame length prefix. The dialer's first frame is the raw 4-byte
 * {@link #PEER_VERSION}; every later frame is one channel byte followed by one whole LMP record (4..1200 bytes). Record
 * contents stay opaque here: LMP decoding and policy live outside the transport.
 */
public final class PeerProtocol
{
    public static final int PEER_VERSION = 0x4c4d5084;
    public static final int HANDSHAKE_BYTES = 4;
    public static final int PACKET_CEILING = 1200;
    public static final int MIN_RECORD_BYTES = 4;
    public static final int MIN_CHANNEL = 0;
    public static final int MAX_CHANNEL = 4;
    public static final int MAX_RECORD_BYTES = PACKET_CEILING;
    /** One channel byte plus the largest valid record. */
    public static final int MAX_FRAME_BYTES = 1 + PACKET_CEILING;
    /** One channel byte plus the smallest valid record envelope. */
    public static final int MIN_FRAME_BYTES = 1 + MIN_RECORD_BYTES;
    public static final int DEFAULT_EVENT_CAPACITY = 256;
    public static final int DEFAULT_CONNECT_TIMEOUT_MILLIS = 3_000;

    private PeerProtocol() { }

    public static boolean isValidChannel(int channel)
    {
        return channel >= MIN_CHANNEL && channel <= MAX_CHANNEL;
    }

    public static boolean isValidRecordLength(int length)
    {
        return length >= MIN_RECORD_BYTES && length <= PACKET_CEILING;
    }

    public static boolean isValidFrameLength(int length)
    {
        return length >= MIN_FRAME_BYTES && length <= MAX_FRAME_BYTES;
    }
}
