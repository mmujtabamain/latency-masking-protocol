package com.mmujtabamain.lmpnetplay.mixin;

import io.netty.channel.Channel;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The Netty channel behind a game connection, to install the network delay stage. */
@Mixin(Connection.class)
public interface ConnectionAccessor {
	@Accessor("channel")
	Channel lmpNetplay$channel();
}
