package com.mmujtabamain.lmpnetplay.server;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.config.ServerConfig;
import com.mmujtabamain.lmpnetplay.mixin.ConnectionAccessor;
import com.mmujtabamain.lmpnetplay.mixin.ServerCommonPacketListenerImplAccessor;
import com.mmujtabamain.lmpnetplay.net.DelayHandler;
import io.netty.channel.Channel;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import com.mmujtabamain.lmpnetplay.lmp.LmpServer;
import com.mmujtabamain.lmpnetplay.net.ActionSequencePayload;
import com.mmujtabamain.lmpnetplay.net.LmpPayload;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server adapter: Minecraft's entity tracking decides interest (a player who starts tracking
 * another subscribes to their actions), LMP records ride {@link LmpPayload}, and after each tick
 * the server tells subscribers which action sequence its vanilla updates now cover.
 */
public final class ServerSide {
	/** The server settings (Fzzy Config), registered by {@link LmpNetplay}. */
	public static ServerConfig config = new ServerConfig();

	private static LmpServer core;
	private static final LmpConfig lmpConfig = new LmpConfig();
	private static boolean wasEnabled = true;
	private static MinecraftServer server;
	private static final Map<Integer, ServerPlayer> players = new HashMap<>();
	/** Tracking pairs (publisher entity id, viewer entity id) seen from Minecraft, applied once both said HELLO. */
	private static final Set<Long> tracking = new HashSet<>();
	private static final Set<Integer> ready = new HashSet<>();
	private static final Map<Integer, Long> received = new HashMap<>();
	private static final Map<Integer, Long> covered = new HashMap<>();
	private static long nextLog;

	private ServerSide() {}

	static long now() {
		return System.nanoTime() / 1_000;
	}

	private static long pair(int publisher, int viewer) {
		return ((long) publisher << 32) | (viewer & 0xFFFF_FFFFL);
	}

	public static void init() {
		ServerLifecycleEvents.SERVER_STARTED.register(s -> {
			server = s;
			core = new LmpServer(lmpConfig, System.nanoTime(), ServerSide::send);
			applySettings();
			LmpNetplay.LOGGER.info("LMP server core ready (direct-preview profile, LMP {}, server wait {} ms, simulated processing delay {} ms)",
				config.enabled ? "on" : "off", config.serverWaitMs, config.simulatedProcessingDelayMs);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
			core = null;
			players.clear();
			tracking.clear();
			ready.clear();
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> {
			ServerPlayer p = handler.getPlayer();
			players.put(p.getId(), p);
			int ipv4 = 0x7F000001;
			int port = 0;
			SocketAddress address = handler.getRemoteAddress();
			if (address instanceof InetSocketAddress inet && inet.getAddress() != null && inet.getAddress().getAddress().length == 4) {
				byte[] a = inet.getAddress().getAddress();
				ipv4 = ((a[0] & 0xFF) << 24) | ((a[1] & 0xFF) << 16) | ((a[2] & 0xFF) << 8) | (a[3] & 0xFF);
				port = inet.getPort();
			}
			if (core != null) core.connect(p.getId(), p.getId(), ipv4, port);
			installDelay(handler);
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> {
			int id = handler.getPlayer().getId();
			players.remove(id);
			ready.remove(id);
			received.remove(id);
			covered.remove(id);
			tracking.removeIf(k -> (int) (k >> 32) == id || (int) (long) k == id);
			if (core != null) core.disconnect(id);
		});
		EntityTrackingEvents.START_TRACKING.register((entity, viewer) -> {
			if (!(entity instanceof ServerPlayer publisher) || publisher == viewer) return;
			tracking.add(pair(publisher.getId(), viewer.getId()));
			if (core != null) core.interest(publisher.getId(), viewer.getId(), true, now());
		});
		EntityTrackingEvents.STOP_TRACKING.register((entity, viewer) -> {
			if (!(entity instanceof ServerPlayer publisher) || publisher == viewer) return;
			tracking.remove(pair(publisher.getId(), viewer.getId()));
			if (core != null) core.interest(publisher.getId(), viewer.getId(), false, now());
		});
		ServerPlayNetworking.registerGlobalReceiver(LmpPayload.TYPE, (payload, context) -> {
			if (core == null) return;
			int id = context.player().getId();
			core.receive(id, payload.channel(), payload.record(), now());
			LmpServer.Session s = core.session(id);
			if (s != null && s.hello && ready.add(id)) {
				LmpNetplay.LOGGER.info("LMP: {} joined (peers {}, peer port {})", context.player().getName().getString(), s.peers(), s.peerPort);
				// Interest that Minecraft established before this client said HELLO.
				for (long k : tracking) {
					int publisher = (int) (k >> 32), viewer = (int) k;
					if (publisher == id || viewer == id) core.interest(publisher, viewer, true, now());
				}
			}
		});
		ServerPlayNetworking.registerGlobalReceiver(ActionSequencePayload.TYPE, (payload, context) -> {
			// Handled on the server thread in order with the vanilla movement packet before it.
			int id = context.player().getId();
			received.merge(id, payload.sequence(), Math::max);
			if (core != null) core.relay(id, payload.sequence(), payload.action());
		});
		ServerTickEvents.END_SERVER_TICK.register(s -> {
			if (core == null) return;
			long now = now();
			applySettings();
			// Vanilla broadcast this tick's player positions during the tick: cover what it saw.
			for (Map.Entry<Integer, Long> e : received.entrySet()) {
				Long before = covered.get(e.getKey());
				if (before != null && before >= e.getValue()) continue;
				covered.put(e.getKey(), e.getValue());
				core.coverage(e.getKey(), e.getValue());
			}
			core.service(now);
			if (config.logIntervalSeconds > 0 && now >= nextLog) {
				nextLog = now + config.logIntervalSeconds * Lmp.SEC;
				if (!ready.isEmpty()) {
					LmpNetplay.LOGGER.info("LMP: {} sessions, {} routes, {} introductions, {} grants, {} revocations so far",
						ready.size(), core.grants().size(), core.metrics.introductions, core.metrics.grants, core.metrics.revocations);
				}
			}
		});
	}

	/**
	 * Copies the settings into the core every tick, so a change from the menu, {@code /config}
	 * or a config sync applies at once. Timing changes are advertised to every client.
	 */
	static void applySettings() {
		config.applyTo(lmpConfig);
		long wait = config.serverWaitMs * Lmp.MS, processing = config.simulatedProcessingDelayMs * Lmp.MS;
		boolean timing = core.serverWait != wait || core.processingDelay != processing;
		core.serverWait = wait;
		core.processingDelay = processing;
		if (timing) core.advertiseTiming();
		core.paused = !config.enabled;
		core.relay = config.relay;
		if (config.enabled != wasEnabled) {
			wasEnabled = config.enabled;
			LmpNetplay.LOGGER.info("LMP switched {} on this server{}", config.enabled ? "on" : "off",
				config.enabled ? "" : ": routes revoked, players fall back to vanilla movement");
		}
	}

	/**
	 * The network simulation stage at the head of the player's pipeline: holds everything the
	 * player sends before the server reads it (processing delay), and everything the server
	 * sends to the player (send delay and jitter).
	 */
	private static void installDelay(net.minecraft.server.network.ServerGamePacketListenerImpl handler) {
		try {
			Channel ch = ((ConnectionAccessor) ((ServerCommonPacketListenerImplAccessor) handler).lmpNetplay$connection()).lmpNetplay$channel();
			if (ch == null || ch.pipeline().get(DelayHandler.NAME) != null) return; // in-memory (singleplayer) or already there
			ch.pipeline().addFirst(DelayHandler.NAME, new DelayHandler(
				new DelayHandler.Direction(() -> config.simulatedProcessingDelayMs, null),
				new DelayHandler.Direction(() -> config.simulatedSendDelayMs, () -> config.simulatedSendJitterMs)));
		} catch (RuntimeException e) {
			LmpNetplay.LOGGER.warn("LMP: could not install the simulated processing delay for {}: {}", handler.getPlayer().getName().getString(), e.toString());
		}
	}

	private static void send(int conn, int channel, byte[] record) {
		ServerPlayer p = players.get(conn);
		if (p != null && ServerPlayNetworking.canSend(p, LmpPayload.TYPE)) ServerPlayNetworking.send(p, new LmpPayload(channel, record));
	}

	/** For the server-side tests and commands: the core, or null when no server runs. */
	public static LmpServer core() {
		return core;
	}
}
