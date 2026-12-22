package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.client.config.ModConfig;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.LmpClient;
import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import com.mmujtabamain.lmpnetplay.net.ActionSequencePayload;
import com.mmujtabamain.lmpnetplay.net.LmpPayload;
import com.mmujtabamain.lmpnetplay.net.PeerNet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.phys.Vec3;

/**
 * Client adapter: says HELLO on the game connection, runs the peer links ({@link PeerNet}),
 * publishes this player's action each tick and shows nearby players' direct previews at once.
 * Vanilla entity updates still arrive and, through coverage, take over again.
 */
public final class ClientSide {
	/** A preview counts as "direct" in the overlay when one arrived this recently. */
	static final long DIRECT_WINDOW = 500 * Lmp.MS;

	static LmpClient core;
	static PeerNet net;
	static int swings;
	private static final Map<Long, Integer> shownSwings = new HashMap<>();
	private static long nextLog;
	private static long sequence;

	private ClientSide() {}

	static long now() {
		return System.nanoTime() / 1_000;
	}

	public static void init() {
		ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> start(mc));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> stop());
		ClientPlayNetworking.registerGlobalReceiver(LmpPayload.TYPE, (payload, context) -> {
			if (core != null) core.receiveUpstream(payload.channel(), payload.record(), now());
		});
		ClientTickEvents.END_CLIENT_TICK.register(ClientSide::tick);
	}

	private static void start(Minecraft mc) {
		stop();
		ModConfig config = ModConfig.get();
		if (!config.enabled || !ClientPlayNetworking.canSend(LmpPayload.TYPE)) return; // vanilla server, or LMP off
		net = new PeerNet(new PeerNet.Events() {
			public void connected(int link, long pair, int ipv4, int port) {
				mc.execute(() -> {
					if (core != null) core.peerConnected(link, pair, ipv4, port, now());
				});
			}

			public void received(int link, int channel, byte[] record) {
				mc.execute(() -> {
					if (core == null) return;
					core.receivePeer(link, channel, record, now());
					applyAll(mc); // show a fresh preview on this frame, not at the next tick
				});
			}

			public void closed(int link) {
				mc.execute(() -> {
					if (core != null) core.peerClosed(link, now());
				});
			}
		});
		int port = net.listen(config.peerPort);
		core = new LmpClient(new LmpConfig(), new LmpClient.Host() {
			public void sendUpstream(int channel, byte[] record) {
				ClientPlayNetworking.send(new LmpPayload(channel, record));
			}

			public boolean sendPeer(int link, int channel, byte[] record) {
				return net != null && net.send(link, channel, record);
			}

			public void dial(long pair, int ipv4, int targetPort) {
				if (net != null) net.dial(pair, ipv4, targetPort);
			}

			public void hangup(int link) {
				if (net != null) net.hangup(link);
			}
		}, port != 0);
		core.hello(port);
		sequence = 0;
		LmpNetplay.LOGGER.info("LMP client started (peer port {})", port);
	}

	private static void stop() {
		if (net != null) net.close();
		net = null;
		core = null;
		shownSwings.clear();
	}

	private static void tick(Minecraft mc) {
		LmpClient c = core;
		LocalPlayer self = mc.player;
		if (c == null || self == null || mc.getConnection() == null) return;
		long now = now();
		PlayerInfo info = mc.getConnection().getPlayerInfo(self.getUUID());
		if (info != null && info.getLatency() > 0) c.rtt = info.getLatency() * Lmp.MS;
		c.service(now);
		if (!c.welcomed()) return;
		// The vanilla movement packet of this tick is already queued; name its sequence after it.
		long seq = c.nextSequence();
		sequence = seq;
		ClientPlayNetworking.send(new ActionSequencePayload(seq));
		int flags = (self.onGround() ? Action.ON_GROUND : 0) | (self.isShiftKeyDown() ? Action.SNEAKING : 0) |
			(self.isSprinting() ? Action.SPRINTING : 0) | (self.isSwimming() ? Action.SWIMMING : 0) |
			(self.isFallFlying() ? Action.FALL_FLYING : 0);
		Action a = new Action(self.getX(), self.getY(), self.getZ(), self.getYRot(), self.getXRot(), self.getYHeadRot(), flags,
			swings & 0xFF);
		c.publish(seq, a.encode(), now);
		applyAll(mc);
		if (now >= nextLog) {
			nextLog = now + 10 * Lmp.SEC;
			LmpNetplay.LOGGER.info("LMP stats: {}", stats(mc));
		}
	}

	/** Shows every remote player's newest uncovered direct preview. Also called after vanilla moves. */
	public static void applyAll(Minecraft mc) {
		LmpClient c = core;
		if (c == null || mc.level == null) return;
		long now = now();
		for (LmpClient.Grant g : c.grants()) {
			if (g.subscriber != c.session) continue;
			LmpClient.Publisher p = c.publisher(g.publisher);
			Integer id = c.playerOf(g.publisher);
			if (p == null || id == null) continue;
			Action a = Action.decode(p.latest(now, c.config.expiry));
			Entity e = mc.level.getEntity(id);
			if (a == null || !(e instanceof RemotePlayer rp)) continue;
			apply(rp, g.publisher, a);
		}
	}

	private static void apply(RemotePlayer rp, long session, Action a) {
		rp.moveOrInterpolateTo(new Vec3(a.x(), a.y(), a.z()), a.yRot(), a.xRot());
		rp.lerpHeadTo(a.headYRot());
		rp.setShiftKeyDown(a.has(Action.SNEAKING));
		rp.setSprinting(a.has(Action.SPRINTING));
		rp.setSwimming(a.has(Action.SWIMMING));
		Integer shown = shownSwings.put(session, a.swings());
		if (shown != null && shown != a.swings()) rp.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
	}

	/** One line per remote player for the overlay: name, path and lead. */
	public static List<String> overlayLines(Minecraft mc) {
		List<String> lines = new ArrayList<>();
		LmpClient c = core;
		if (c == null) {
			lines.add("LMP: off");
			return lines;
		}
		if (!c.welcomed()) {
			lines.add("LMP: waiting for the server");
			return lines;
		}
		long now = now();
		long lead = c.metrics.leadCount == 0 ? 0 : c.metrics.leadSum / c.metrics.leadCount / Lmp.MS;
		lines.add("LMP: " + c.grants().size() + " routes, " + c.links().size() + " links, previews lead vanilla by " + lead + " ms");
		if (mc.level == null) return lines;
		for (var player : mc.level.players()) {
			if (player == mc.player) continue;
			Long session = c.sessionOf(player.getId());
			boolean direct = session != null && c.direct(session, now, DIRECT_WINDOW);
			lines.add((direct ? "\u25cf direct  " : "\u25cb server  ") + player.getName().getString());
		}
		return lines;
	}

	static String stats(Minecraft mc) {
		LmpClient c = core;
		if (c == null) return "off";
		long lead = c.metrics.leadCount == 0 ? 0 : c.metrics.leadSum / c.metrics.leadCount;
		int direct = 0;
		long now = now();
		if (mc.level != null) {
			for (var player : mc.level.players()) {
				Long session = c.sessionOf(player.getId());
				if (session != null && c.direct(session, now, DIRECT_WINDOW)) direct++;
			}
		}
		return "session=" + Long.toHexString(c.session) + " seq=" + sequence + " routes=" + c.grants().size() + " links=" +
			c.links().size() + " directPlayers=" + direct + " sent=" + c.metrics.previewsSent + " received=" +
			c.metrics.previewsReceived + " leadUs=" + lead + " leadSamples=" + c.metrics.leadCount + " probesOk=" +
			c.metrics.probeSuccesses + " unauthorized=" + c.metrics.unauthorized;
	}
}
