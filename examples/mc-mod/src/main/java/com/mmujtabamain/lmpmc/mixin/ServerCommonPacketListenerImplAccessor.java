package com.mmujtabamain.lmpmc.mixin;

import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the server-side Connection for read-only capture lifecycle wiring on play join. */
@Mixin(ServerCommonPacketListenerImpl.class)
public interface ServerCommonPacketListenerImplAccessor
{
    @Accessor("connection")
    Connection lmp$captureConnection();
}
