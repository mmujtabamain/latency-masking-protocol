package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import net.minecraft.client.Minecraft;

/**
 * Owner-thread sink extension point for the LMP client session. All callbacks run on the client
 * thread from the capture owner pump / tick observer path, never on the packet tap or worker.
 */
public interface ClientCaptureSink
{
    default void onSnapshot(PacketSnapshot snapshot) { }

    default void onObservation(CaptureObservation observation) { }

    default void onTickEnd(Minecraft client) { }
}
