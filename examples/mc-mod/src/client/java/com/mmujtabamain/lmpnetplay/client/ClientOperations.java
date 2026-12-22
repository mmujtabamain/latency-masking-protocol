package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.Trace;
import com.mmujtabamain.lmpnetplay.action.Kind;
import com.mmujtabamain.lmpnetplay.lmp.LmpClient;
import com.mmujtabamain.lmpnetplay.lmp.Operations;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;

/**
 * Plugs Minecraft's actions into LMP's decided operations. The core decides what is shown and
 * when it is settled; here is only, per {@link Kind}, which outgoing packet it is and which
 * clientbound packet shows it. That packet is built here from the publisher's own entity, never
 * taken from the peer, and goes through vanilla's normal handler. Client thread only.
 */
public final class ClientOperations implements Operations.Handler {
	private final LmpClient core;
	/** Players whose next vanilla result was already shown (publisher session). */
	private final Map<Long, Long> echoes = new HashMap<>();
	private static boolean dispatching;
	private static boolean visible;

	ClientOperations(LmpClient core) {
		this.core = core;
	}

	/** The operation this outgoing packet carries, or null for everything LMP leaves alone. */
	static byte[] payload(Packet<?> packet) {
		return packet instanceof ServerboundPunchPacket ? new byte[] {Kind.PUNCH} : null;
	}

	private RemotePlayer player(long publisher) {
		Integer id = core.playerOf(publisher);
		Minecraft mc = Minecraft.getInstance();
		return id != null && mc.level != null && mc.level.getEntity(id) instanceof RemotePlayer p ? p : null;
	}

	@Override
	public boolean show(long publisher, long sequence, byte[] payload) {
		Trace.log("peer-receive", "operation-" + payload[0], publisher, sequence);
		RemotePlayer player = player(publisher);
		ClientPacketListener listener = Minecraft.getInstance().getConnection();
		if (player == null || listener == null || payload.length != 1 || payload[0] != Kind.PUNCH) return false;
		// What the server sends for a punch (handlePunch): the held item's attack swing.
		var packet = new ClientboundSwingAnimationPacket(player, InteractionHand.MAIN_HAND,
			player.getItemInHand(InteractionHand.MAIN_HAND).getAttackAnimation());
		visible = false;
		dispatching = true;
		try {
			packet.handle(listener);
		} finally {
			dispatching = false;
		}
		Trace.log(visible ? "client-apply" : "client-skip", "operation-" + payload[0], publisher, sequence);
		return visible;
	}

	@Override
	public void settle(long publisher, long sequence, Operations.Outcome outcome, boolean shown) {
		Trace.log("client-settle", outcome + (shown ? "-shown" : ""), publisher, sequence);
		// The server's own swing follows on the same connection. A refused swing that is already
		// playing cannot be taken back, so it just finishes.
		if (outcome == Operations.Outcome.ACCEPTED && shown) echoes.put(publisher, sequence);
		else echoes.remove(publisher);
	}

	/** Vanilla started (or, mid-swing, refused) a swing on a remote player. */
	public static void swung(boolean started) {
		if (dispatching) visible = started;
	}

	/** Whether this vanilla swing is the accepted result of one already shown. */
	boolean consumeEcho(int entity) {
		if (dispatching) return false;
		Long session = core.sessionOf(entity);
		Long sequence = session == null ? null : echoes.remove(session);
		if (session != null) Trace.log(sequence == null ? "client-vanilla" : "client-echo", "swing", session, sequence == null ? 0 : sequence);
		return sequence != null;
	}
}
