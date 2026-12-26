package com.mmujtabamain.lmpmc.capture;

/** Explicit main-thread pre-handling gate; never evaluated in the packet tap. */
@FunctionalInterface
public interface PreHandleGate
{
    PreHandleGate NONE = snapshot -> { };

    void preHandle(PacketSnapshot snapshot);
}
