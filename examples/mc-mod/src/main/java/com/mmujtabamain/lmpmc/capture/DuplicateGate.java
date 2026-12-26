package com.mmujtabamain.lmpmc.capture;

/** Explicit main-thread duplicate-suppression gate; never evaluated in the packet tap. */
@FunctionalInterface
public interface DuplicateGate
{
    DuplicateGate NONE = snapshot -> false;

    boolean isDuplicate(PacketSnapshot snapshot);
}
