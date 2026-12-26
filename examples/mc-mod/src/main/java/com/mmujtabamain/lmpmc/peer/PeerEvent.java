package com.mmujtabamain.lmpmc.peer;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;

import java.util.Objects;

/**
 * Immutable peer-link lifecycle events. Netty threads only enqueue these to the owner-thread inbox; policy, decoding
 * and native-core decisions happen after an owner-thread drain.
 */
public sealed interface PeerEvent
        permits PeerEvent.Connected, PeerEvent.Received, PeerEvent.Closed
{
    int linkId();

    /** Alias matching the transport callback vocabulary. */
    default int link()
    {
        return linkId();
    }

    /** A link is ready to carry framed records. Accepted links carry pair 0. */
    record Connected(int linkId, long pair, int ipv4, int port) implements PeerEvent
    {
        @Override
        public int link()
        {
            return linkId;
        }
    }

    /** One bounded, validated, owned frame. */
    record Received(int linkId, int channel, OwnedBytes record) implements PeerEvent
    {
        public Received
        {
            Objects.requireNonNull(record, "record");
            PeerFrame.validateChannel(channel);
            PeerFrame.validateRecordLength(record.length());
        }

        public Received(int linkId, PeerFrame frame)
        {
            this(linkId, Objects.requireNonNull(frame, "frame").channel(), frame.record());
        }

        @Override
        public int link()
        {
            return linkId;
        }

        public int recordLength()
        {
            return record.length();
        }

        public byte[] recordBytes()
        {
            return record.copy();
        }

        public PeerFrame frame()
        {
            return new PeerFrame(channel, record);
        }
    }

    /**
     * A link ended. Emitted once per opened link (or failed dial attempt); {@code graceful} is true for local
     * hangup/close and false for dial failure, reset or protocol failure.
     */
    record Closed(int linkId, long pair, boolean graceful) implements PeerEvent
    {
        public Closed(int linkId)
        {
            this(linkId, 0L, false);
        }

        @Override
        public int link()
        {
            return linkId;
        }
    }
}
