package com.mmujtabamain.lmpnetplay.bot;

import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Lifecycle;
import io.netty.channel.ChannelFutureListener;
import java.net.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.SystemReport;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.TickablePacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.Services;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.progress.LoggingLevelLoadListener;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.notifications.EmptyNotificationService;
import net.minecraft.server.notifications.NotificationManager;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.ProfileResolver;
import net.minecraft.server.players.UserNameToIdResolver;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.debugchart.LocalSampleLogger;
import net.minecraft.util.debugchart.SampleLogger;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;
import net.minecraft.world.phys.Vec3;

/**
 * The trial's hidden server: Minecraft's own server on an empty world, filled only with what a
 * vanilla client receives. Players on it have no network: what it sends them goes to a sink.
 */
final class SpeculativeServer extends MinecraftServer {
	private final LocalSampleLogger samples = new LocalSampleLogger(4);
	final Map<Integer, ServerPlayer> mirrored = new HashMap<>();
	volatile boolean ready;
	int view = 3; // chunks around the players it runs actions for

	static SpeculativeServer start(Path dir) throws Exception {
		LevelStorageSource.LevelStorageAccess storage = LevelStorageSource.createDefault(dir).createAccess("speculative");
		PackRepository packs = ServerPacksSource.createPackRepository(storage);
		packs.reload();
		WorldDataConfiguration data = new WorldDataConfiguration(new DataPackConfig(List.of("vanilla"), List.of()), FeatureFlags.DEFAULT_FLAGS);
		LevelSettings settings = new LevelSettings("Speculative", GameType.SURVIVAL, LevelSettings.DifficultySettings.DEFAULT, true, data);
		WorldLoader.InitConfig init = new WorldLoader.InitConfig(new WorldLoader.PackConfig(packs, data, false, true),
			Commands.CommandSelection.DEDICATED, LevelBasedPermissionSet.OWNER);
		WorldStem stem = Util.blockUntilDone(executor -> WorldLoader.load(init, context -> {
			Registry<LevelStem> none = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable()).freeze();
			var registries = context.datapackWorldRegistries();
			// No terrain of its own: every block comes from the real server's chunk packets.
			FlatLevelGeneratorSettings empty = FlatLevelGeneratorSettings.getDefault(registries.lookupOrThrow(Registries.BIOME),
				registries.lookupOrThrow(Registries.STRUCTURE_SET), registries.lookupOrThrow(Registries.PLACED_FEATURE));
			empty.getLayersInfo().clear();
			empty.updateLayers();
			var dimensions = registries.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value()
				.createWorldDimensions().replaceOverworldGenerator(registries, new FlatLevelSource(empty));
			var complete = dimensions.bake(none);
			return new WorldLoader.DataLoadOutput<>(new LevelDataAndDimensions.WorldDataAndGenSettings(
				new PrimaryLevelData(settings, complete.specialWorldProperty(), complete.lifecycle()),
				new WorldGenSettings(new WorldOptions(0L, false, false), dimensions)), complete.dimensionsRegistryAccess());
		}, WorldStem::new, Util.backgroundExecutor(), executor)).get();
		SpeculativeServer server = MinecraftServer.spin(thread -> new SpeculativeServer(thread, storage, packs, stem));
		while (!server.ready) {
			if (server.isStopped()) throw new IllegalStateException("the speculative server stopped while starting");
			Thread.sleep(2);
		}
		return server;
	}

	private SpeculativeServer(Thread thread, LevelStorageSource.LevelStorageAccess storage, PackRepository packs, WorldStem stem) {
		super(thread, storage, packs, stem, Optional.empty(), Proxy.NO_PROXY, DataFixers.getDataFixer(),
			new Services(null, com.mojang.authlib.services.ServicesKeySet.EMPTY, null, new Names(), new Profiles()),
			LoggingLevelLoadListener.forDedicatedServer(), false, new NotificationManager(), 0L);
	}

	@Override
	protected boolean initServer() {
		setPlayerList(new PlayerList(this, registries(), playerDataStorage, new EmptyNotificationService()) {});
		loadLevel();
		// Nothing of its own: it only runs players' actions and what they set off.
		getGameRules().set(GameRules.SPAWN_MOBS, false, this);
		getGameRules().set(GameRules.RANDOM_TICK_SPEED, 0, this);
		getGameRules().set(GameRules.ADVANCE_TIME, false, this);
		getGameRules().set(GameRules.NATURAL_HEALTH_REGENERATION, false, this);
		getGameRules().set(GameRules.ADVANCE_WEATHER, false, this);
		getPlayerList().setViewDistance(view);
		ready = true;
		return true;
	}

	/** Runs on the server thread and waits: never from the server thread itself. */
	<T> T on(java.util.function.Supplier<T> job) {
		return submit(job).join();
	}

	// ----------------------------------------------------------------------------------------
	// The mirror: state from the real server's packets, without telling the viewers.

	private static final int SILENT = Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

	LevelChunk chunk(int x, int z) {
		return overworld().getChunk(x, z);
	}

	/** Sets the real server's state. Returns whether this world already had it. */
	boolean setBlock(BlockPos pos, BlockState state) {
		if (!overworld().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return true; // not copied: too far away to matter
		LevelChunk chunk = chunk(pos.getX() >> 4, pos.getZ() >> 4);
		if (chunk.getBlockState(pos) == state) return true;
		chunk.setBlockState(pos, state, SILENT);
		return false;
	}

	void mirror(Packet<?> packet) {
		ServerLevel level = overworld();
		switch (packet) {
			case ClientboundLevelChunkWithLightPacket p -> chunk(p.x(), p.z()).replaceWithPacketData(p.x(), p.z(), p.chunkData());
			case ClientboundBlockUpdatePacket p -> setBlock(p.getPos(), p.getBlockState());
			case ClientboundSectionBlocksUpdatePacket p -> p.runUpdates((pos, state) -> setBlock(pos.immutable(), state));
			case ClientboundAddEntityPacket p -> {
				if (p.getType() == net.minecraft.world.entity.EntityTypes.PLAYER || level.getEntity(p.getId()) != null) return;
				Entity e = p.getType().create(level, EntitySpawnReason.LOAD);
				if (e == null) return;
				e.recreateFromPacket(p);
				if (e instanceof Mob mob) mob.removeFreeWill(); // its own decisions stay with the real server
				level.addFreshEntity(e);
			}
			case ClientboundSetEntityDataPacket p -> {
				Entity e = level.getEntity(p.id());
				if (e != null) e.getEntityData().assignValues(p.packedItems());
			}
			case ClientboundSetEquipmentPacket p -> {
				if (level.getEntity(p.getEntity()) instanceof LivingEntity e) p.getSlots().forEach(s -> e.setItemSlot(s.getFirst(), s.getSecond().copy()));
			}
			case ClientboundEntityPositionSyncPacket p -> {
				Entity e = level.getEntity(p.id());
				if (e != null && !(e instanceof ServerPlayer)) e.snapTo(p.position().endPosition());
			}
			case ClientboundRemoveEntitiesPacket p -> p.entityIds().forEach((java.util.function.IntConsumer) id -> {
				Entity e = level.getEntity(id);
				if (e != null && !(e instanceof ServerPlayer)) e.discard();
			});
			default -> {
			}
		}
	}

	/** A player of the real server, with the same id, whose own packets go to {@code sink}. */
	ServerPlayer join(String name, int id, Vec3 at, GameType mode, Consumer<Packet<?>> sink) {
		GameProfile profile = new GameProfile(UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8)), name);
		ClientInformation d = ClientInformation.createDefault();
		ClientInformation info = new ClientInformation(d.language(), view, d.chatVisibility(), d.chatColors(), d.modelCustomisation(),
			d.mainHand(), d.textFilteringEnabled(), d.allowsListing(), d.particleStatus());
		ServerPlayer player = new ServerPlayer(this, overworld(), profile, info);
		player.setId(id);
		player.snapTo(at.x, at.y, at.z, 0f, 0f);
		Local connection = new Local(sink);
		getPlayerList().placeNewPlayer(connection, player, new CommonListenerCookie(profile, 0, info, false, CommonListenerCookie.createInitial(profile, false).debugInfo()));
		getConnection().getConnections().add(connection);
		player.setGameMode(mode);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		mirrored.put(id, player);
		return player;
	}

	/** A connection without a network: sends go to the sink, the client's routine answers are given at once. */
	private final class Local extends Connection {
		private final Consumer<Packet<?>> sink;
		private PacketListener listener;

		Local(Consumer<Packet<?>> sink) {
			super(PacketFlow.SERVERBOUND);
			this.sink = sink;
		}

		@Override
		public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T packetListener) {
			listener = packetListener;
		}

		@Override
		public void send(Packet<?> packet) {
			send(packet, null, true);
		}

		@Override
		public void send(Packet<?> packet, ChannelFutureListener done) {
			send(packet, done, true);
		}

		@Override
		public void send(Packet<?> packet, ChannelFutureListener done, boolean flush) {
			if (listener instanceof net.minecraft.server.network.ServerGamePacketListenerImpl game) {
				if (packet instanceof ClientboundPlayerPositionPacket p) {
					Vec3 at = p.change().position();
					schedule(() -> game.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(p.id(), at.x, at.y, at.z, p.change().yRot(), p.change().xRot())));
				} else if (packet instanceof ClientboundChunkBatchFinishedPacket) {
					schedule(() -> game.handleChunkBatchReceived(new ServerboundChunkBatchReceivedPacket(64f)));
				}
			}
			sink.accept(packet);
		}

		private void schedule(Runnable r) {
			SpeculativeServer.this.schedule(SpeculativeServer.this.wrapRunnable(r));
		}

		@Override
		public void tick() {
			if (listener instanceof TickablePacketListener t) t.tick();
		}

		@Override
		public boolean isConnected() {
			return true;
		}

		@Override
		public boolean isConnecting() {
			return false;
		}

		@Override
		public void flushChannel() {}

		@Override
		public void disconnect(Component reason) {
			System.out.println("speculative player disconnected: " + reason.getString());
		}

		@Override
		public void disconnect(DisconnectionDetails details) {
			disconnect(details.reason());
		}
	}

	private static final class Names implements UserNameToIdResolver {
		public void add(NameAndId id) {}

		public Optional<NameAndId> get(String name) {
			return Optional.of(NameAndId.createOffline(name));
		}

		public Optional<NameAndId> get(UUID id) {
			return Optional.empty();
		}

		public void resolveOfflineUsers(boolean value) {}

		public void save() {}
	}

	private static final class Profiles implements ProfileResolver {
		public Optional<GameProfile> fetchByName(String name) {
			return Optional.empty();
		}

		public Optional<GameProfile> fetchById(UUID id) {
			return Optional.empty();
		}
	}

	@Override public int getMaxPlayers() { return 64; }
	@Override protected SampleLogger getTickTimeLogger() { return samples; }
	@Override public boolean isTickTimeLoggingEnabled() { return false; }
	@Override public SystemReport fillServerSystemReport(SystemReport report) { return report; }
	@Override public boolean isHardcore() { return false; }
	@Override public LevelBasedPermissionSet operatorUserPermissions() { return LevelBasedPermissionSet.ALL; }
	@Override public PermissionSet getFunctionCompilationPermissions() { return LevelBasedPermissionSet.OWNER; }
	@Override public boolean shouldRconBroadcast() { return false; }
	@Override public boolean isDedicatedServer() { return false; }
	@Override public int getRateLimitPacketsPerSecond() { return 0; }
	@Override public int getCommandSpamThresholdSeconds() { return 0; }
	@Override public int getChatSpamThresholdSeconds() { return 0; }
	@Override public boolean useNativeTransport() { return false; }
	@Override public boolean isPublished() { return false; }
	@Override public boolean shouldInformAdmins() { return false; }
	@Override public boolean isSingleplayerOwner(NameAndId who) { return true; } // no keep-alive or speed kicks
}
