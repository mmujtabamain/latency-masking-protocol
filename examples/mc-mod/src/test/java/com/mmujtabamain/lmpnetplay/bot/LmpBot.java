package com.mmujtabamain.lmpnetplay.bot;

import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.speculative.Carried;
import com.mmujtabamain.lmpnetplay.lmp.Operations;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.LmpClient;
import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import com.mmujtabamain.lmpnetplay.net.LmpPayload;
import com.mmujtabamain.lmpnetplay.net.PeerNet;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.SimpleChannelInboundHandler;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.network.CompressionDecoder;
import net.minecraft.network.CompressionEncoder;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.server.network.EventLoopGroupHolder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.phys.Vec3;

/**
 * A headless Minecraft client for the LMP check: it logs in to a real server over the game
 * protocol (offline mode), using Minecraft's own framing, compression and packet codecs and its
 * packet ID tables, answers what the server requires, walks, and runs the mod's real LMP client
 * and peer links. Packets it does not need are skipped unread.
 */
public final class LmpBot {
	enum Phase { LOGIN, CONFIGURATION, PLAY }

	final String name;
	final LmpConfig config = new LmpConfig();
	final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
	final PeerNet peers;
	final LmpClient lmp;
	Channel channel;
	int compressionThreshold = -1;
	volatile Phase phase = Phase.LOGIN;
	volatile boolean closed;
	volatile String closeReason = "";
	double x, y, z;
	float yRot;
	boolean positioned;
	long seq;
	/** Vanilla entity updates received per entity id, and when the last one arrived. */
	final Map<Integer, Integer> vanillaUpdates = new HashMap<>();
	/** Coverage records received, and those with no vanilla position since the one before (spec 7.2). */
	int coverages, earlyCoverages;
	private boolean movedSinceCoverage;
	/** Actions of the other bot seen here (spec 9.8), by outcome, and vanilla swings. */
	int shown, accepted, rejected, expired, completed, swings;
	/** This bot's screen, when it runs a hidden server (BotScreen). */
	Operations.Handler screen;
	java.util.function.Consumer<ByteBuf> game;
	int entity;
	long serverRtt = 2_000;

	private final Map<String, Integer> loginOut = ids(LoginProtocols.SERVERBOUND_TEMPLATE.details());
	private final Map<Integer, String> loginIn = byId(LoginProtocols.CLIENTBOUND_TEMPLATE.details());
	private final Map<String, Integer> configOut = ids(ConfigurationProtocols.SERVERBOUND_TEMPLATE.details());
	private final Map<Integer, String> configIn = byId(ConfigurationProtocols.CLIENTBOUND_TEMPLATE.details());
	private final Map<String, Integer> playOut = ids(GameProtocols.SERVERBOUND_TEMPLATE.details());
	private final Map<Integer, String> playIn = byId(GameProtocols.CLIENTBOUND_TEMPLATE.details());

	static Map<String, Integer> ids(ProtocolInfo.Details d) {
		Map<String, Integer> m = new HashMap<>();
		d.listPackets((type, id) -> m.put(type.id().getPath(), id));
		return m;
	}

	static Map<Integer, String> byId(ProtocolInfo.Details d) {
		Map<Integer, String> m = new HashMap<>();
		d.listPackets((type, id) -> m.put(id, type.id().getPath()));
		return m;
	}

	static long now() {
		return System.nanoTime() / 1_000;
	}

	LmpBot(String name) {
		this(name, Lmp.MODE_PEERS | Lmp.MODE_OPERATIONS);
	}

	/** {@code mode}: the HELLO mode bits of the mod's client modes (config.Mode). */
	LmpBot(String name, int mode) {
		this.name = name;
		this.peers = new PeerNet(new PeerNet.Events() {
			public void connected(int link, long pair, int ipv4, int port) {
				tasks.add(() -> lmp.peerConnected(link, pair, ipv4, port, now()));
			}

			public void received(int link, int ch, byte[] record) {
				tasks.add(() -> lmp.receivePeer(link, ch, record, now()));
			}

			public void closed(int link) {
				tasks.add(() -> lmp.peerClosed(link, now()));
			}
		});
		int port = peers.listen(0);
		this.lmp = new LmpClient(config, new LmpClient.Host() {
			public void sendUpstream(int ch, byte[] record) {
				sendPayload("lmp-netplay:lmp", out -> LmpPayload.CODEC.encode(out, new LmpPayload(ch, record)));
			}

			public boolean sendPeer(int link, int ch, byte[] record) {
				return peers.send(link, ch, record);
			}

			public void dial(long pair, int ipv4, int targetPort) {
				peers.dial(pair, ipv4, targetPort);
			}

			public void hangup(int link) {
				peers.hangup(link);
			}
		}, port != 0 ? mode : mode & ~Lmp.MODE_PEERS);
		this.peerPort = port;
		lmp.operations(new Operations.Handler() {
			public void preview(long publisher, long sequence, byte[] payload) {
				shown++;
				if (screen != null) screen.preview(publisher, sequence, payload);
			}

			public void settle(long publisher, long sequence, Operations.Outcome outcome) {
				switch (outcome) {
					case ACCEPTED -> accepted++;
					case REJECTED -> rejected++;
					case EXPIRED -> expired++;
				}
				if (screen != null) screen.settle(publisher, sequence, outcome);
			}

			public void complete(long publisher, long sequence) {
				completed++;
				if (screen != null) screen.complete(publisher, sequence);
			}
		});
	}

	final int peerPort;

	void connect(String host, int port) {
		EventLoopGroupHolder loops = EventLoopGroupHolder.remote(true);
		channel = new Bootstrap().group(loops.eventLoopGroup()).channel(loops.channelCls())
			.option(ChannelOption.TCP_NODELAY, true)
			.handler(new ChannelInitializer<>() {
				@Override
				protected void initChannel(Channel ch) {
					ch.pipeline()
						.addLast("splitter", new Varint21FrameDecoder(null))
						.addLast("prepender", new Varint21LengthFieldPrepender())
						.addLast("bot", new Handler());
				}
			})
			.connect(host, port).syncUninterruptibly().channel();
		// Handshake (intent: login), then login start.
		send(0, out -> {
			out.writeVarInt(SharedConstants.getProtocolVersion());
			out.writeUtf(host);
			out.writeShort(port);
			out.writeVarInt(2);
		});
		send(loginOut.get("hello"), out -> {
			out.writeUtf(name, 16);
			out.writeUUID(UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8)));
		});
	}

	interface Writer {
		void write(FriendlyByteBuf out);
	}

	void send(int id, Writer w) {
		if (channel == null || !channel.isActive()) return;
		FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
		out.writeVarInt(id);
		w.write(out);
		channel.writeAndFlush(out);
	}

	void sendPlay(String packet, Writer w) {
		Integer id = playOut.get(packet);
		if (id == null) throw new IllegalStateException("no serverbound play packet " + packet);
		send(id, w);
	}

	void sendPayload(String identifier, Writer body) {
		if (phase != Phase.PLAY) return;
		sendPlay("custom_payload", out -> {
			out.writeUtf(identifier);
			body.write(out);
		});
	}

	/** Sees a copy of every frame after login (packet id first); used by the speculative server trial. */
	java.util.function.BiConsumer<Phase, ByteBuf> observer;

	private final class Handler extends SimpleChannelInboundHandler<ByteBuf> {
		@Override
		protected void channelRead0(ChannelHandlerContext ctx, ByteBuf frame) {
			if (observer != null && phase != Phase.LOGIN) observer.accept(phase, Unpooled.copiedBuffer(frame));
			if (game != null && phase == Phase.PLAY) {
				ByteBuf copy = Unpooled.copiedBuffer(frame);
				tasks.add(() -> game.accept(copy)); // in order with the LMP records
			}
			FriendlyByteBuf in = new FriendlyByteBuf(frame);
			int id = in.readVarInt();
			switch (phase) {
				case LOGIN -> login(ctx, loginIn.get(id), in);
				case CONFIGURATION -> configuration(configIn.get(id), in);
				case PLAY -> play(playIn.get(id), in);
			}
		}

		@Override
		public void channelInactive(ChannelHandlerContext ctx) {
			if (!closed) System.out.println(name + ": disconnected in " + phase + (closeReason.isEmpty() ? "" : " (" + closeReason + ")"));
			closed = true;
		}

		@Override
		public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
			closeReason = cause.toString();
			System.out.println(name + ": connection error " + cause);
			ctx.close();
		}
	}

	private void login(ChannelHandlerContext ctx, String packet, FriendlyByteBuf in) {
		if (System.getenv("LMP_BOT_TRACE") != null) System.out.println(name + " login <- " + packet);
		if ("custom_query".equals(packet)) {
			// Login queries from mods: this bot knows none, so it answers each with no payload.
			int transaction = in.readVarInt();
			send(loginOut.get("custom_query_answer"), out -> {
				out.writeVarInt(transaction);
				out.writeBoolean(false);
			});
		} else if ("apply_options".equals(packet)) {
			send(loginOut.get("options_applied"), out -> {});
		} else if ("setup_compression".equals(packet)) {
			// Since 26.x the threshold is only announced here; login_finished switches it on.
			compressionThreshold = in.readVarInt();
		} else if ("login_finished".equals(packet)) {
			// Profile and session id, then the connection options: bit 2 turns compression on,
			// inbound now, outbound after the acknowledgement (as the vanilla client does).
			byte options = in.getByte(in.writerIndex() - 1);
			boolean compression = (options & 2) != 0 && compressionThreshold >= 0;
			if (compression) ctx.pipeline().addAfter("splitter", "decompress", new CompressionDecoder(compressionThreshold, false));
			send(loginOut.get("login_acknowledged"), out -> {});
			if (compression) ctx.pipeline().addAfter("prepender", "compress", new CompressionEncoder(compressionThreshold));
			phase = Phase.CONFIGURATION;
			send(configOut.get("client_information"), out -> ServerboundClientInformationPacket.STREAM_CODEC.encode(out,
				new ServerboundClientInformationPacket(information())));
		} else if ("login_disconnect".equals(packet)) {
			closeReason = "login refused";
			ctx.close();
		}
	}

	int viewDistance;

	private ClientInformation information() {
		ClientInformation d = ClientInformation.createDefault();
		return viewDistance == 0 ? d : new ClientInformation(d.language(), viewDistance, d.chatVisibility(), d.chatColors(), d.modelCustomisation(),
			d.mainHand(), d.textFilteringEnabled(), d.allowsListing(), d.particleStatus());
	}

	private void configuration(String packet, FriendlyByteBuf in) {
		if (System.getenv("LMP_BOT_TRACE") != null) System.out.println(name + " config <- " + packet);
		if (packet == null) return;
		switch (packet) {
			case "select_known_packs" -> {
				// Claim exactly the packs the server offered (the vanilla data this bot does not read).
				byte[] packs = new byte[in.readableBytes()];
				in.readBytes(packs);
				send(configOut.get("select_known_packs"), out -> out.writeBytes(packs));
			}
			case "keep_alive" -> {
				long v = in.readLong();
				send(configOut.get("keep_alive"), out -> out.writeLong(v));
			}
			case "cookie_request" -> {
				// No cookies stored: answer with the key and no payload.
				String key = in.readUtf();
				send(configOut.get("cookie_response"), out -> {
					out.writeUtf(key);
					out.writeBoolean(false);
				});
			}
			case "ping" -> {
				int v = in.readInt();
				send(configOut.get("pong"), out -> out.writeInt(v));
			}
			case "finish_configuration" -> {
				send(configOut.get("finish_configuration"), out -> {});
				phase = Phase.PLAY;
				tasks.add(this::joined);
			}
			default -> {
			}
		}
	}

	private void joined() {
		sendPlay("player_loaded", out -> {});
		// Fabric API: this client receives the mod's payload channel.
		sendPayload("minecraft:register", out -> out.writeBytes("lmp-netplay:lmp".getBytes(StandardCharsets.US_ASCII)));
		lmp.hello(peerPort);
	}

	private void play(String packet, FriendlyByteBuf in) {
		if (packet == null) return;
		switch (packet) {
			case "login" -> entity = in.readInt();
			case "keep_alive" -> {
				long v = in.readLong();
				sendPlay("keep_alive", out -> out.writeLong(v));
			}
			case "ping" -> {
				int v = in.readInt();
				sendPlay("pong", out -> out.writeInt(v));
			}
			case "chunk_batch_finished" -> sendPlay("chunk_batch_received", out -> out.writeFloat(20f));
			case "player_position" -> {
				ClientboundPlayerPositionPacket p = ClientboundPlayerPositionPacket.STREAM_CODEC.decode(in);
				Vec3 pos = p.change().position();
				tasks.add(() -> {
					x = pos.x;
					y = pos.y;
					z = pos.z;
					positioned = true;
					sendPlay("accept_teleportation", out -> ServerboundAcceptTeleportationPacket.STREAM_CODEC.encode(out,
						new ServerboundAcceptTeleportationPacket(p.id(), pos.x, pos.y, pos.z, p.change().yRot(), p.change().xRot())));
				});
			}
			case "custom_payload" -> {
				String identifier = in.readUtf();
				if (!"lmp-netplay:lmp".equals(identifier)) return;
				LmpPayload payload = LmpPayload.CODEC.decode(in);
				tasks.add(() -> {
					long before = lmp.metrics.coverageReceived;
					lmp.receiveUpstream(payload.channel(), payload.record(), now());
					if (lmp.metrics.coverageReceived == before) return;
					coverages++;
					if (!movedSinceCoverage) earlyCoverages++;
					movedSinceCoverage = false;
				});
			}
			case "swing_animation" -> {
				int entity = in.readVarInt();
				tasks.add(() -> {
					if (lmp.sessionOf(entity) != null) swings++;
				});
			}
			case "move_entity_pos", "move_entity_pos_rot", "entity_position_sync" -> {
				int entity = in.readVarInt();
				tasks.add(() -> {
					vanillaUpdates.merge(entity, 1, Integer::sum);
					Long session = lmp.sessionOf(entity);
					if (session != null) movedSinceCoverage = true;
				});
			}
			default -> {
			}
		}
	}

	/**
	 * Handles network events and LMP timers. Called every few milliseconds between ticks, as the
	 * real client does on every rendered frame, so probe replies are not held for a whole tick.
	 */
	void drain() {
		for (Runnable r; (r = tasks.poll()) != null; ) r.run();
		lmp.rtt = serverRtt;
		lmp.service(now());
	}

	/** One client tick (50 ms): move, send the vanilla move then the action. */
	void tick(double targetX, double targetZ, double speed) {
		drain();
		long now = now();
		if (phase != Phase.PLAY || !positioned) return;
		double dx = targetX - x, dz = targetZ - z, d = Math.sqrt(dx * dx + dz * dz);
		if (d > 1e-3) {
			double step = Math.min(speed, d);
			x += dx / d * step;
			z += dz / d * step;
			yRot = (float) Math.toDegrees(Math.atan2(-dx, dz));
		}
		sendPlay("move_player_pos_rot", out -> ServerboundMovePlayerPacket.PosRot.STREAM_CODEC.encode(out,
			new ServerboundMovePlayerPacket.PosRot(x, y, z, yRot, 0f, true, false)));
		sendPlay("client_tick_end", out -> {});
		if (!lmp.welcomed()) return;
		long s = lmp.nextSequence();
		seq = s;
		byte[] element = new Action(x, y, z, yRot, 0f, yRot, Action.ON_GROUND).encode();
		sendPayload("lmp-netplay:seq", out -> {
			out.writeVarLong(s);
			out.writeByteArray(element);
		});
		lmp.publish(s, element, now);
	}

	/** One punch, as the mod's client sends it: the operation, then vanilla's packet. */
	void punch() {
		if (phase != Phase.PLAY || !positioned) return;
		act(net.minecraft.network.protocol.game.ServerboundPunchPacket.INSTANCE);
	}

	/** One carried packet, as the mod's client sends it: the operation, then vanilla's packet. */
	void act(Packet<?> packet) {
		byte[] payload = Carried.encode(packet);
		lmp.submit(payload, now());
		sendPlay(packet.type().id().getPath(), out -> out.writeBytes(payload, 1, payload.length - 1));
	}

	void close() {
		peers.close();
		if (channel != null) channel.close();
	}
}
