package com.mmujtabamain.lmpmc.capture;

/** Async sink for captured snapshots. Calls may run on the dedicated capture worker thread. */
@FunctionalInterface
public interface SnapshotHandler
{
    void accept(PacketSnapshot snapshot) throws Exception;
}
