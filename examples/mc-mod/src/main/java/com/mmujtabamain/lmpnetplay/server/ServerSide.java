package com.mmujtabamain.lmpnetplay.server;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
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
	/** Mean wait between a client's action reaching the server and other clients seeing it: half
	 * a 50 ms tick, plus the player tracker's two-tick update interval on average. */
	public static final long SERVER_WAIT = 50 * Lmp.MS;

	private static LmpServer core;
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
			core = new LmpServer(new LmpConfig(), System.nanoTime(), ServerSide::send);
			core.serverWait = SERVER_WAIT;
			LmpNetplay.LOGGER.info("LMP server core ready (direct-preview profile, server wait {} ms)", SERVER_WAIT / Lmp.MS);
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
			received.merge(context.player().getId(), payload.sequence(), Math::max);
		});
		ServerTickEvents.END_SERVER_TICK.register(s -> {
			if (core == null) return;
			long now = now();
			// Vanilla broadcast this tick's player positions during the tick: cover what it saw.
			for (Map.Entry<Integer, Long> e : received.entrySet()) {
				Long before = covered.get(e.getKey());
				if (before != null && before >= e.getValue()) continue;
				covered.put(e.getKey(), e.getValue());
				core.coverage(e.getKey(), e.getValue());
			}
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

	private static void send(int conn, int channel, byte[] record) {
		ServerPlayer p = players.get(conn);
		if (p != null && ServerPlayNetworking.canSend(p, LmpPayload.TYPE)) ServerPlayNetworking.send(p, new LmpPayload(channel, record));
	}

	/** For the server-side tests and commands: the core, or null when no server runs. */
	public static LmpServer core() {
		return core;
	}
}
