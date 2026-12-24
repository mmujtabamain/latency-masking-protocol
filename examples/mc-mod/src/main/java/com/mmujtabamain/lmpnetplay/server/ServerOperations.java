package com.mmujtabamain.lmpnetplay.server;

import com.mmujtabamain.lmpnetplay.Trace;
import com.mmujtabamain.lmpnetplay.lmp.CoreServer;
import com.mmujtabamain.lmpnetplay.speculative.Carried;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;

/**
 * Marks for the viewers where the results of one player packet begin and end, for every carried
 * packet in one place. Vanilla sends sounds and swings while it handles the packet, block changes
 * at the end of that tick, and blocks moved by a piston at the end of the next: so an operation
 * is complete one whole tick after the one that ran it. Server thread only.
 */
public final class ServerOperations {
	private static Map<Integer, Long> thisTick = new HashMap<>(), lastTick = new HashMap<>();

	private ServerOperations() {}

	/** Vanilla handles this packet next (PacketProcessorMixin): it is accepted, its results follow. */
	public static void handling(ServerPlayer player, Packet<?> packet) {
		CoreServer core = ServerSide.core();
		int kind = Carried.kind(packet);
		if (core == null || kind == 0) return;
		long operation = core.open(player.getId(), kind);
		if (operation == 0) return;
		Trace.log("server-handle", "operation-" + kind, player.getId(), operation);
		core.decide(player.getId(), operation, true);
		thisTick.put(player.getId(), operation);
	}

	static void tick(CoreServer core) {
		lastTick.forEach(core::complete);
		lastTick = thisTick;
		thisTick = new HashMap<>();
	}

	static void clear() {
		thisTick.clear();
		lastTick.clear();
	}
}
