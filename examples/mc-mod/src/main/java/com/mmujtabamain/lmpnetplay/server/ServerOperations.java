package com.mmujtabamain.lmpnetplay.server;

import com.mmujtabamain.lmpnetplay.Trace;
import com.mmujtabamain.lmpnetplay.lmp.LmpServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Ties vanilla's handling of one packet to the LMP operation it carries: {@link #begin} when
 * vanilla starts on it, {@link #result} right before it sends the visible result (accepted, so
 * viewers hear the decision first), {@link #end} when it is done (nothing sent: rejected).
 * Server thread only, one packet at a time.
 */
public final class ServerOperations {
	private static ServerPlayer player;
	private static long operation;

	private ServerOperations() {}

	public static void begin(ServerPlayer by, int kind) {
		LmpServer core = ServerSide.core();
		player = by;
		operation = core == null ? 0 : core.open(by.getId(), kind);
		if (operation != 0) Trace.log("server-handle", "operation-" + kind, by.getId(), operation);
	}

	public static void result(Entity entity) {
		if (entity == player) decide(true);
	}

	public static void end(ServerPlayer by) {
		if (by == player) decide(false);
		player = null;
	}

	private static void decide(boolean accept) {
		LmpServer core = ServerSide.core();
		if (operation == 0 || core == null) return;
		Trace.log("server-decide", accept ? "accept" : "reject", player.getId(), operation);
		core.decide(player.getId(), operation, accept);
		operation = 0;
	}
}
