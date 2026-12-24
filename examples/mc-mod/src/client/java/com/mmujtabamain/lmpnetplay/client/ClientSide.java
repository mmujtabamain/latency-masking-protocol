package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.Trace;
import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.config.ClientConfig;
import com.mmujtabamain.lmpnetplay.config.Mode;
import com.mmujtabamain.lmpnetplay.mixin.ConnectionAccessor;
import com.mmujtabamain.lmpnetplay.net.DelayHandler;
import io.netty.channel.Channel;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.CoreClient;
import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import com.mmujtabamain.lmpnetplay.net.ActionSequencePayload;
import com.mmujtabamain.lmpnetplay.net.ClientboundHook;
import com.mmujtabamain.lmpnetplay.net.LmpPayload;
import com.mmujtabamain.lmpnetplay.net.PeerNet;
import com.mmujtabamain.lmpnetplay.speculative.Carried;
import com.mmujtabamain.lmpnetplay.speculative.Speculation;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.Entity;

/**
 * Client adapter: says HELLO on the game connection, runs the peer links ({@link PeerNet}),
 * publishes changed state after outgoing packets and shows nearby players' direct previews at once.
 * Vanilla entity updates still arrive and, through coverage, take over again.
 */
public final class ClientSide {
	/** A preview counts as "direct" in the overlay when one arrived this recently. */
	static final long DIRECT_WINDOW = 500 * Lmp.MS;

	/** This client's settings (Fzzy Config), registered by {@link LmpNetplayClient}. */
	public static ClientConfig config = new ClientConfig();

	static CoreClient core;
	private static final LmpConfig lmpConfig = new LmpConfig();
	private static Mode appliedMode;
	private static int peerPort;
	static PeerNet net;
	private static Speculation speculation;
	private static long nextLog;
	private static long sequence;
	private static Action lastSent;
	private static long lastSentAt;

	private ClientSide() {}

	static long now() {
		return System.nanoTime() / 1_000;
	}

	public static void init() {
		ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> start(mc));
		ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> stop());
		ClientPlayNetworking.registerGlobalReceiver(LmpPayload.TYPE, (payload, context) -> {
			if (core == null) return;
			core.receiveUpstream(payload.channel(), payload.record(), now());
			applyAll(Minecraft.getInstance());
		});
		ClientTickEvents.END_CLIENT_TICK.register(ClientSide::tick);
		// A chunk the server sends again replaces every guess in it.
		ClientChunkEvents.CHUNK_LOAD.register(BlockGuesses::replaced);
		ClientboundHook.skip = packet -> speculation != null && speculation.seen(packet);
	}

	private static void start(Minecraft mc) {
		stop();
		installDelay(mc);
		if (!ClientPlayNetworking.canSend(LmpPayload.TYPE)) return; // a server without the mod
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
		net.sendDelay = new DelayHandler.Direction(() -> config.sendingDelayMs, null);
		net.receiveDelay = new DelayHandler.Direction(() -> config.receivingDelayMs, null);
		int port = net.listen(0);
		peerPort = port;
		appliedMode = mode();
		// Always started, even in SERVER mode, so the mode can change without rejoining.
		core = new CoreClient(lmpConfig, new CoreClient.Host() {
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
		}, bits(appliedMode));
		speculation = new Speculation(new ClientGame(core), SpeculativeHost::get);
		BlockGuesses.speculation = speculation;
		BlockGuesses.enter(mc.level);
		core.operations(speculation);
		core.hello(port);
		sequence = 0;
		LmpNetplay.LOGGER.info("LMP client started (LMP {}, peer port {})", config.lmp ? "on" : "off", port);
	}

	private static void stop() {
		if (net != null) net.close();
		net = null;
		if (core != null) {
			core.close();
			core = null;
		}
		speculation = null;
		BlockGuesses.speculation = null;
		BlockGuesses.enter(null);
		SpeculativeHost.want(false);
		lastSent = null;
		Prediction.reconcile(null, now());
	}

	private static void tick(Minecraft mc) {
		if (config.showServerHitboxes && mc.level != null && mc.player != null) {
			try (var ignored = mc.collectPerTickGizmos()) {
				for (var player : mc.level.players()) {
					if (!(player instanceof RemotePlayer) || player.isInvisibleTo(mc.player)) continue;
					var offset = player.getPositionCodec().getBase().subtract(player.position());
					Gizmos.cuboid(player.getBoundingBox().move(offset), GizmoStyle.stroke(0xFF00E5FF, 2f));
				}
			}
		}
		CoreClient c = core;
		LocalPlayer self = mc.player;
		if (c == null || self == null || mc.getConnection() == null) return;
		applySettings(c);
		long now = now();
		PlayerInfo info = mc.getConnection().getPlayerInfo(self.getUUID());
		if (info != null && info.getLatency() > 0) c.rtt = info.getLatency() * Lmp.MS;
		c.service(now);
		if (!c.welcomed()) return;
		SpeculativeHost.want(appliedMode != Mode.SERVER);
		if (appliedMode != Mode.SERVER) speculation.tick();
		publish(c, self, now); // Heartbeat for idle connections and changes between packets.
		applyAll(mc);
		if (now >= nextLog) {
			nextLog = now + LOG_INTERVAL;
			LmpNetplay.LOGGER.info("LMP stats: {}", stats(mc));
		}
	}

	private static boolean playing(Connection connection) {
		Minecraft mc = Minecraft.getInstance();
		return mc != null && mc.isSameThread() && mc.getConnection() != null &&
			mc.getConnection().getConnection() == connection && mc.player != null &&
			core != null && core.welcomed() && appliedMode != Mode.SERVER;
	}

	/** Vanilla is about to queue this packet: an operation is named to the server, and previewed, just before it. */
	public static void packetSending(Connection connection, Packet<?> packet) {
		if (Carried.kind(packet) == 0 || !playing(connection)) return;
		byte[] payload = Carried.encode(packet);
		long operation = core.submit(payload, now());
		Trace.log("client-send", "operation-" + payload[0], core.session, operation);
	}

	/** Vanilla queued a packet: changed public state follows it. */
	public static void packetSent(Connection connection) {
		if (playing(connection)) publish(core, Minecraft.getInstance().player, now());
	}

	private static void publish(CoreClient c, LocalPlayer self, long now) {
		int flags = (self.onGround() ? Action.ON_GROUND : 0) | (self.isShiftKeyDown() ? Action.SNEAKING : 0) |
			(self.isSprinting() ? Action.SPRINTING : 0) | (self.isSwimming() ? Action.SWIMMING : 0) |
			(self.isFallFlying() ? Action.FALL_FLYING : 0);
		Action a = new Action(self.getX(), self.getY(), self.getZ(), self.getYRot(), self.getXRot(), self.getYHeadRot(), flags);
		if (a.equals(lastSent) && now - lastSentAt < 50 * Lmp.MS) return;
		lastSent = a;
		lastSentAt = now;
		long seq = c.nextSequence();
		sequence = seq;
		Trace.log("client-send", "state", c.session, seq);
		byte[] element = a.encode();
		ClientPlayNetworking.send(new ActionSequencePayload(seq, element));
		c.publish(seq, element, now);
	}

	/** Shows every remote player's newest uncovered direct preview. Also called after vanilla moves. */
	public static void applyAll(Minecraft mc) {
		CoreClient c = core;
		if (c == null || mc.level == null) return;
		long now = now();
		BlockGuesses.enter(mc.level);
		Prediction.reconcile(appliedMode == Mode.SERVER ? null : c, now);
		if (appliedMode == Mode.SERVER) return;
		for (CoreClient.Publisher p : c.publishers()) {
			Integer id = c.playerOf(p.session);
			if (id == null) continue;
			Action a = Action.decode(p.latest(now, c.config.expiry));
			Entity e = mc.level.getEntity(id);
			if (a == null || !(e instanceof RemotePlayer rp)) continue;
			Prediction.show(rp, p, a);
		}
	}

	/**
	 * Applies the settings every tick, so the menu, {@code /config client} or a file change takes
	 * effect at once: protocol timers and caps, and the mode (a later HELLO, spec 6).
	 */
	private static void applySettings(CoreClient c) {
		Mode mode = mode();
		if (mode != appliedMode) {
			LmpNetplay.LOGGER.info("LMP switched {} on this client", config.lmp ? "on" : "off");
			appliedMode = mode;
			if (mode == Mode.SERVER) speculation.reset(true);
			c.setMode(bits(mode), peerPort);
		}
	}

	/** The LMP switch: on is adaptive direct previews, with the server relay where there is no route. */
	static Mode mode() {
		return config.lmp ? Mode.ADAPTIVE : Mode.SERVER;
	}

	static int bits(Mode mode) {
		return mode == Mode.SERVER ? 0 : mode.bits | Lmp.MODE_RELAY | Lmp.MODE_OPERATIONS;
	}

	private static final long LOG_INTERVAL = 10 * Lmp.SEC;

	/** The network simulation stage at the head of the game connection: holds everything sent and received. */
	private static void installDelay(Minecraft mc) {
		try {
			if (mc.getConnection() == null) return;
			Channel ch = ((ConnectionAccessor) mc.getConnection().getConnection()).lmpNetplay$channel();
			if (ch == null || ch.pipeline().get(DelayHandler.NAME) != null) return;
			ch.pipeline().addFirst(DelayHandler.NAME, new DelayHandler(
				new DelayHandler.Direction(() -> config.receivingDelayMs, null),
				new DelayHandler.Direction(() -> config.sendingDelayMs, null)));
		} catch (RuntimeException e) {
			LmpNetplay.LOGGER.warn("LMP: could not install the simulated network delay: {}", e.toString());
		}
	}

	/** One line per remote player for the overlay: name, path and lead. */
	public static List<String> overlayLines(Minecraft mc) {
		List<String> lines = new ArrayList<>();
		CoreClient c = core;
		if (c == null) {
			lines.add("LMP: off");
			return lines;
		}
		if (!c.welcomed()) {
			lines.add("LMP: waiting for the server");
			return lines;
		}
		long now = now();
		long lead = c.metrics.recentLead(now);
		String sim = (config.sendingDelayMs > 0 ? ", sending delay " + config.sendingDelayMs + " ms" : "") +
			(config.receivingDelayMs > 0 ? ", receiving delay " + config.receivingDelayMs + " ms" : "");
		lines.add((appliedMode == Mode.SERVER ? "LMP off" : "LMP on") + ": " + c.grants().size() + " routes, " + c.links().size() +
			" links, preview lead " + (lead < 0 ? "—" : lead / Lmp.MS + " ms") + sim);
		if (mc.level == null) return lines;
		for (var player : mc.level.players()) {
			if (player == mc.player) continue;
			Long session = c.sessionOf(player.getId());
			boolean direct = session != null && c.direct(session, now, DIRECT_WINDOW);
			boolean relayed = !direct && session != null && c.relayed(session, now, DIRECT_WINDOW);
			lines.add((direct ? "\u25cf direct  " : relayed ? "\u25d0 relay  " : "\u25cb server  ") + player.getName().getString());
		}
		return lines;
	}

	static String stats(Minecraft mc) {
		CoreClient c = core;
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
			c.metrics.probeSuccesses + " unauthorized=" + c.metrics.unauthorized +
			" speculativeServer=" + (SpeculativeHost.get() != null ? "on" : "off") + " actionsShown=" + speculation.shown + " late=" + speculation.late +
			" unknown=" + speculation.unknown + " matched=" + speculation.matched() + " corrected=" + speculation.corrected();
	}
}
