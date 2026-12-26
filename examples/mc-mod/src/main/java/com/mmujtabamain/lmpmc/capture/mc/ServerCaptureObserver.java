package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Owner-thread server capture lifecycle and snapshot sink for LMP server coordination. */
public interface ServerCaptureObserver
{
    default void onSessionStart() { }

    default void onSessionStop() { }

    default void onPlayerJoin(ServerPlayer player, Connection connection) { }

    default void onPlayerDisconnect(ServerPlayer player, Connection connection) { }

    default void onOwnerSnapshot(PacketSnapshot snapshot) { }

    default void onServerTick(MinecraftServer server) { }
}
