package com.mmujtabamain.lmpmc.preview;

/** Sequence numbers belong to one publisher and stream for the current play session. */
public record PacketId(int publisher, int stream, long sequence)
{
    public PacketId
    {
        if (publisher < 0 || !PreviewElements.isCoveredStream(stream) || sequence <= 0)
            throw new IllegalArgumentException("Invalid preview packet ID");
    }
}
