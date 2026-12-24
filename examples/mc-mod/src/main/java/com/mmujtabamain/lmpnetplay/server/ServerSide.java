package com.mmujtabamain.lmpnetplay.server;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.Trace;
import com.mmujtabamain.lmpnetplay.config.ServerConfig;
import com.mmujtabamain.lmpnetplay.mixin.ConnectionAccessor;
import com.mmujtabamain.lmpnetplay.mixin.ServerCommonPacketListenerImplAccessor;
import com.mmujtabamain.lmpnetplay.net.DelayHandler;
import io.netty.channel.Channel;
import me.fzzyhmstrs.fzzy_config.api.ConfigApiJava;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.CoverageGate;
import com.mmujtabamain.lmpnetplay.lmp.CoreServer;
import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import com.mmujtabamain.lmpnetplay.net.ActionSequencePayload;
import com.mmujtabamain.lmpnetplay.net.LmpPayload;
import com.mmujtabamain.lmpnetplay.speculative.SpeculativeServer;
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
 * another subscribes to their actions), LMP records ride {@link LmpPayload}, and after a tick that
 * broadcast a player the server tells subscribers which of their sequences that state covers.
 */
public final class ServerSide {
	/** The server settings (Fzzy Config), registered by {@link LmpNetplay}. */
	public static ServerConfig config = new ServerConfig();

	private static CoreServer core;
	private static final LmpConfig lmpConfig = new LmpConfig();
	private static MinecraftServer server;
	private static final Map<Integer, ServerPlayer> players = new HashMap<>();
	/** Tracking pairs (publisher entity id, viewer entity id) seen from Minecraft, applied once both said HELLO. */
	private static final Set<Long> tracking = new HashSet<>();
	private static final Set<Integer> ready = new HashSet<>();
	private static final CoverageGate coverage = new CoverageGate();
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
			core = new CoreServer(lmpConfig, System.nanoTime(), ServerSide::send);
			core.serverWait = 50 * Lmp.MS; // vanilla: about a tick plus the client's interpolation
			applySettings();
			LmpNetplay.LOGGER.info("LMP server core ready (relay {}, processing delay {} ms)",
				config.relayEnabled ? "on" : "off", config.processingDelayMs);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(s -> {
			if (core != null) {
				core.close();
				core = null;
			}
			players.clear();
			tracking.clear();
			ready.clear();
			coverage.clear();
			ServerOperations.clear();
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
			coverage.remove(id);
			tracking.removeIf(k -> (int) (k >> 32) == id || (int) (long) k == id);
			if (core != null) core.disconnect(id);
		});
		EntityTrackingEvents.START_TRACKING.register((entity, viewer) -> {
			if (!(entity instanceof ServerPlayer publisher) || publisher == viewer || SpeculativeServer.owns(entity)) return;
			tracking.add(pair(publisher.getId(), viewer.getId()));
			if (core != null) core.interest(publisher.getId(), viewer.getId(), true, now());
		});
		EntityTrackingEvents.STOP_TRACKING.register((entity, viewer) -> {
			if (!(entity instanceof ServerPlayer publisher) || publisher == viewer || SpeculativeServer.owns(entity)) return;
			tracking.remove(pair(publisher.getId(), viewer.getId()));
			if (core != null) core.interest(publisher.getId(), viewer.getId(), false, now());
		});
		ServerPlayNetworking.registerGlobalReceiver(LmpPayload.TYPE, (payload, context) -> {
			if (core == null) return;
			int id = context.player().getId();
			core.receive(id, payload.channel(), payload.record(), now());
			CoreServer.SessionInfo s = core.session(id);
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
			coverage.received(id, payload.sequence());
			Trace.log("server-handle", "state", id, payload.sequence());
			if (core != null) core.relay(id, payload.sequence(), payload.action());
		});
		ServerTickEvents.END_SERVER_TICK.register(s -> {
			if (core == null) return;
			long now = now();
			applySettings();
			// Only players whose state vanilla evaluated for its viewers this tick: cover what that saw.
			coverage.drain((id, sequence) -> {
				core.coverage(id, sequence);
				Trace.log("server-coverage", "state", id, sequence);
			});
			ServerOperations.tick(core);
			core.service(now);
			if (now >= nextLog) {
				nextLog = now + 10 * Lmp.SEC;
				if (!ready.isEmpty()) {
					LmpNetplay.LOGGER.info("LMP: {} sessions, {} routes, {} introductions, {} grants, {} revocations so far",
						ready.size(), core.grants().size(), core.metrics.introductions, core.metrics.grants, core.metrics.revocations);
				}
			}
		});
	}

	/** Vanilla is sending this player's state to its viewers now (ServerEntityMixin). */
	public static void broadcast(ServerPlayer player) {
		if (SpeculativeServer.owns(player)) return;
		coverage.broadcast(player.getId());
		Trace.log("server-broadcast", "state", player.getId(), 0);
	}

	/**
	 * Copies the settings into the core every tick, so a change from the menu, {@code /config}
	 * or a config sync applies at once. Timing changes are advertised to every client.
	 */
	static void applySettings() {
		long processing = config.processingDelayMs * Lmp.MS;
		if (core.processingDelay == processing && core.relay == config.relayEnabled) return;
		if (core.processingDelay != processing) {
			core.processingDelay = processing;
			core.advertiseTiming();
		}
		if (config.relayEnabled != core.relay) {
			core.relay = config.relayEnabled;
			LmpNetplay.LOGGER.info("LMP server relay switched {}", config.relayEnabled ? "on" : "off");
		}
		// The menu and commands both mutate the registered config. Broadcast the
		// complete accepted state once, after applying all changes for this tick.
		ConfigApiJava.network().syncConfig(config, server);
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
				new DelayHandler.Direction(() -> config.processingDelayMs, null), null));
		} catch (RuntimeException e) {
			LmpNetplay.LOGGER.warn("LMP: could not install the simulated processing delay for {}: {}", handler.getPlayer().getName().getString(), e.toString());
		}
	}

	private static void send(int conn, int channel, byte[] record) {
		ServerPlayer p = players.get(conn);
		if (p != null && ServerPlayNetworking.canSend(p, LmpPayload.TYPE)) ServerPlayNetworking.send(p, new LmpPayload(channel, record));
	}

	/** For the server-side tests and commands: the core, or null when no server runs. */
	public static CoreServer core() {
		return core;
	}
}
