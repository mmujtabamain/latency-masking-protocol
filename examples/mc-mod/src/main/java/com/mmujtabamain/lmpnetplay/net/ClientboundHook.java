package com.mmujtabamain.lmpnetplay.net;

import java.util.function.Predicate;
import net.minecraft.network.protocol.Packet;

/** Set by the client: whether a packet of the real server repeats what was already shown early. */
public final class ClientboundHook {
	public static volatile Predicate<Packet<?>> skip = p -> false;

	private ClientboundHook() {}
}
