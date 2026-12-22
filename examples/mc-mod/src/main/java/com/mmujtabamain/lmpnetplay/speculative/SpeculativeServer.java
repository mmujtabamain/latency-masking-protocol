package com.mmujtabamain.lmpnetplay.speculative;

import com.mmujtabamain.lmpnetplay.action.Action;
import com.mojang.authlib.GameProfile;
import com.mojang.serialization.Lifecycle;
import io.netty.channel.ChannelFutureListener;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import net.minecraft.SystemReport;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.Services;
import net.minecraft.server.TickTask;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.progress.LoggingLevelLoadListener;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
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
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;

/**
 * The hidden server: Minecraft's own server on an empty world, inside the client. It does nothing by
 * itself. {@link #perform} gives it the blocks around one player's action, runs that action under
 * vanilla's rules and returns the events a viewer would be sent at once. The world is frozen, so
 * nothing that develops later (water, TNT, a button popping back) happens here.
 *
 * <p>It has its own loop and never enters {@code runServer}, {@code tickServer} or {@code stopServer},
 * where Fabric announces servers: other mods, and this mod's server side, do not see it as one.
 */
public final class SpeculativeServer extends MinecraftServer {
	/** Chunks around each player that are kept ready (empty ones, filled per action). */
	private static final int VIEW = 5;
	private static final int SILENT = Block.UPDATE_SKIP_ALL_SIDEEFFECTS;
	private static final MethodHandle RUN_BLOCK_EVENTS = method(ServerLevel.class, "runBlockEvents", MethodType.methodType(void.class));
	private static final MethodHandle BROADCAST = method(ServerChunkCache.class, "broadcastChangedChunks", MethodType.methodType(void.class, ProfilerFiller.class));
	private static final VarHandle BLOCK_EVENTS = field(ServerLevel.class, "blockEvents", ObjectLinkedOpenHashSet.class);

	private final LocalSampleLogger samples = new LocalSampleLogger(4);
	private final Path directory;
	private final CompletableFuture<Void> started = new CompletableFuture<>();
	private final Map<Integer, Mirror> players = new HashMap<>();
	private List<Packet<?>> events; // what the viewer is sent during perform()
	private int viewer;
	private volatile boolean stopping;

	/** Private vanilla methods by handle, not mixin, so that the headless bots run the same class. */
	private static MethodHandle method(Class<?> owner, String name, MethodType type) {
		try {
			return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVirtual(owner, name, type);
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	private static VarHandle field(Class<?> owner, String name, Class<?> type) {
		try {
			return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVarHandle(owner, name, type);
		} catch (ReflectiveOperationException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	/** Whether this server or level belongs to a hidden server: this mod's hooks must ignore it. */
	public static boolean owns(Entity entity) {
		return entity.level() instanceof ServerLevel level && level.getServer() instanceof SpeculativeServer;
	}

	/** Loads the game data and starts the loop. Takes seconds: call it off the game thread. */
	public static SpeculativeServer start() throws Exception {
		Path dir = Files.createTempDirectory("lmp-speculative");
		SpeculativeServer server = null;
		try {
			server = start(dir);
			server.started.get(60, TimeUnit.SECONDS);
			return server;
		} catch (Exception e) {
			if (server != null) server.close();
			else delete(dir);
			throw e;
		}
	}

	private static SpeculativeServer start(Path dir) throws Exception {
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
			Map<net.minecraft.resources.ResourceKey<LevelStem>, LevelStem> stems = new HashMap<>();
			registries.lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.FLAT).value().createWorldDimensions().dimensions()
				.forEach((key, flat) -> stems.put(key, new LevelStem(flat.type(), new FlatLevelSource(empty))));
			var dimensions = new WorldDimensions(stems);
			var complete = dimensions.bake(none);
			return new WorldLoader.DataLoadOutput<>(new LevelDataAndDimensions.WorldDataAndGenSettings(
				new PrimaryLevelData(settings, complete.specialWorldProperty(), complete.lifecycle()),
				new WorldGenSettings(new WorldOptions(0L, false, false), dimensions)), complete.dimensionsRegistryAccess());
		}, WorldStem::new, Util.backgroundExecutor(), executor)).get();
		SpeculativeServer[] server = new SpeculativeServer[1];
		Thread thread = new Thread(() -> server[0].loop(), "LMP speculative server");
		thread.setDaemon(true);
		server[0] = new SpeculativeServer(thread, dir, storage, packs, stem);
		thread.start();
		return server[0];
	}

	private SpeculativeServer(Thread thread, Path directory, LevelStorageSource.LevelStorageAccess storage, PackRepository packs, WorldStem stem) {
		super(thread, storage, packs, stem, Optional.empty(), Proxy.NO_PROXY, DataFixers.getDataFixer(),
			new Services(null, com.mojang.authlib.services.ServicesKeySet.EMPTY, null, new Names(), new Profiles()),
			LoggingLevelLoadListener.forDedicatedServer(), false, new NotificationManager(), 0L);
		this.directory = directory;
	}

	@Override
	protected boolean initServer() {
		setPlayerList(new PlayerList(this, registries(), playerDataStorage, new EmptyNotificationService()) {});
		getPlayerList().setViewDistance(VIEW);
		loadLevel();
		for (ServerLevel level : getAllLevels()) level.noSave = true;
		tickRateManager().setFrozen(true);
		return true;
	}

	@Override
	protected boolean shouldRun(TickTask task) {
		return true; // vanilla defers tasks to its own loop's spare time, which this one does not keep
	}

	private void loop() {
		try {
			initServer();
			started.complete(null);
			while (!stopping) {
				long next = Util.getNanos() + 50_000_000L;
				if (!players.isEmpty()) tick();
				while (!stopping && Util.getNanos() < next) {
					boolean worked = pollTask();
					for (ServerLevel level : getAllLevels()) worked |= level.getChunkSource().pollTask();
					// An action wakes this thread at once; a finished chunk does not, so look for those.
					if (!worked) LockSupport.parkNanos("waiting for an action", Math.min(players.isEmpty() ? 50_000_000L : 2_000_000L, Math.max(1, next - Util.getNanos())));
				}
			}
		} catch (Throwable t) {
			failure = t;
			if (!started.completeExceptionally(t)) LOG.error("LMP: the speculative server stopped", t);
		} finally {
			stopping = true;
			dispose();
		}
	}

	private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("lmp-netplay");
	private volatile Throwable failure;

	/** Chunk loading, tracking and the players' own clocks (digging time). The world itself is frozen. */
	private void tick() {
		for (ServerLevel level : getAllLevels()) if (!level.players().isEmpty()) level.tick(() -> true);
		for (Mirror m : players.values()) {
			m.player.connection.tick();
			m.player.connection.chunkSender.sendNextChunks(m.player);
		}
	}

	/** Still running: false after {@link #close} or an error. */
	public boolean alive() {
		return !stopping;
	}

	public void close() {
		stopping = true;
		LockSupport.unpark(getRunningThread());
	}

	private void dispose() {
		players.clear();
		for (ServerLevel level : getAllLevels()) {
			try {
				// Not level.close(): it saves every chunk first, and nothing here is ever kept.
				level.getChunkSource().chunkMap.close();
				level.getChunkSource().getLightEngine().close();
			} catch (Exception e) {
				LOG.debug("LMP: closing the speculative world", e);
			}
		}
		try {
			storageSource.close();
		} catch (Exception e) {
			LOG.debug("LMP: closing the speculative storage", e);
		}
		delete(directory);
	}

	private static void delete(Path dir) {
		try (var files = Files.walk(dir)) {
			files.sorted(Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
		} catch (java.io.IOException e) {
			LOG.debug("LMP: {} was not removed", dir, e);
		}
	}

	// ----------------------------------------------------------------------------------------
	// Players: the viewer and those near them.

	private static final class Mirror {
		ServerPlayer player;
	}

	/** Keeps the players' places loaded, and forgets those who are gone. Cheap: call it every client tick. */
	public void follow(ResourceKey<Level> dimension, Actor viewer, Collection<Actor> others) {
		execute(() -> {
			ServerLevel level = getLevel(dimension);
			players.entrySet().removeIf(e -> {
				boolean stays = level != null && e.getValue().player.level() == level &&
					(e.getKey() == viewer.entity() || others.stream().anyMatch(a -> a.entity() == e.getKey()));
				if (!stays) leave(e.getValue());
				return !stays;
			});
			if (level == null) return;
			this.viewer = viewer.entity();
			place(level, viewer);
			for (Actor a : others) place(level, a);
		});
	}

	private void leave(Mirror m) {
		getPlayerList().getPlayers().remove(m.player);
		m.player.level().removePlayerImmediately(m.player, Entity.RemovalReason.DISCARDED);
	}

	/** The player with the real server's entity id, as it now stands. Joins them the first time. */
	private ServerPlayer place(ServerLevel level, Actor a) {
		Mirror m = players.get(a.entity());
		if (m != null && !m.player.getUUID().equals(a.uuid())) {
			leave(players.remove(a.entity()));
			m = null;
		}
		Action at = a.pose();
		if (m == null) {
			GameProfile profile = new GameProfile(a.uuid(), a.name());
			ClientInformation d = ClientInformation.createDefault();
			ClientInformation info = new ClientInformation(d.language(), VIEW, d.chatVisibility(), d.chatColors(), d.modelCustomisation(),
				d.mainHand(), d.textFilteringEnabled(), d.allowsListing(), d.particleStatus());
			m = new Mirror();
			m.player = new ServerPlayer(this, level, profile, info);
			m.player.setId(a.entity());
			m.player.snapTo(at.x(), at.y(), at.z(), at.yRot(), at.xRot());
			// Not placeNewPlayer: that is where mods hear of a player joining.
			new ServerGamePacketListenerImpl(this, new Local(a.entity()), m.player, CommonListenerCookie.createInitial(profile, false));
			getPlayerList().getPlayers().add(m.player);
			level.addNewPlayer(m.player);
			m.player.initInventoryMenu();
			m.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
			players.put(a.entity(), m);
		}
		ServerPlayer p = m.player;
		p.absSnapTo(at.x(), at.y(), at.z(), at.yRot(), at.xRot());
		p.setYHeadRot(at.headYRot());
		p.setOnGround(at.has(Action.ON_GROUND));
		p.setShiftKeyDown(at.has(Action.SNEAKING));
		if (p.gameMode.getGameModeForPlayer() != a.mode()) p.setGameMode(a.mode());
		level.getChunkSource().move(p);
		return p;
	}

	// ----------------------------------------------------------------------------------------
	// One action.

	/**
	 * Runs {@code packet} as {@code actor} on {@code box} and returns what the viewer would be sent
	 * at once ({@code box} null: an action without blocks), or null when this server cannot tell (that place is not ready): then the real server's
	 * answer is waited for. On the server thread; {@code done} runs there too.
	 */
	public void perform(ResourceKey<Level> dimension, Actor actor, Actor viewer, BlockBox box,
		Packet<? super ServerGamePacketListener> packet, Consumer<List<Packet<?>>> done) {
		execute(() -> {
			List<Packet<?>> result = null;
			try {
				result = perform(dimension, actor, viewer, box, packet);
			} catch (Throwable t) {
				LOG.warn("LMP: an action could not be run early ({}): {}", packet.type().id(), t.toString());
				LOG.debug("LMP: details", t);
			} finally {
				events = null;
				done.accept(result);
			}
		});
	}

	private List<Packet<?>> perform(ResourceKey<Level> dimension, Actor actor, Actor viewer, BlockBox box,
		Packet<? super ServerGamePacketListener> packet) throws Throwable {
		ServerLevel level = getLevel(dimension);
		if (level == null) return null;
		this.viewer = viewer.entity();
		ServerPlayer watching = place(level, viewer);
		ServerPlayer acting = place(level, actor);
		if (box == null) return punch(level, acting, watching, packet);
		BlockPos far = box.min().offset(2 * BlockBox.SIDE, 2 * BlockBox.UP, 2 * BlockBox.SIDE);
		for (int x = box.min().getX() >> 4; x <= far.getX() >> 4; x++) for (int z = box.min().getZ() >> 4; z <= far.getZ() >> 4; z++) {
			if (level.getChunkSource().getChunkNow(x, z) == null || !level.shouldTickBlocksAt(ChunkPos.pack(x, z)) ||
				!level.getChunkSource().chunkMap.isChunkTracked(watching, x, z)) return null;
		}
		box.forEach((pos, state) -> {
			if (level.isOutsideBuildHeight(pos)) return;
			LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
			if (chunk.getBlockState(pos) != state) chunk.setBlockState(pos.immutable(), state, SILENT);
		});
		acting.setItemInHand(InteractionHand.MAIN_HAND, actor.mainHand().copy());
		acting.setItemInHand(InteractionHand.OFF_HAND, actor.offHand().copy());
		List<Packet<?>> seen = events = new ArrayList<>();
		packet.handle(acting.connection);
		RUN_BLOCK_EVENTS.invoke(level);
		BROADCAST.invoke(level.getChunkSource(), (ProfilerFiller) InactiveProfiler.INSTANCE);
		events = null;
		acting.doCloseContainer(); // a chest it opened: the next one must open too
		// What would happen later is the real server's: forget it.
		BoundingBox all = new BoundingBox(box.min().getX() - 64, level.getMinY(), box.min().getZ() - 64, far.getX() + 64, level.getMaxY(), far.getZ() + 64);
		level.getBlockTicks().clearArea(all);
		level.getFluidTicks().clearArea(all);
		((ObjectLinkedOpenHashSet<?>) BLOCK_EVENTS.get(level)).clear();
		List<Entity> made = new ArrayList<>();
		level.getAllEntities().forEach(e -> {
			if (!(e instanceof ServerPlayer)) made.add(e);
		});
		made.forEach(Entity::discard);
		List<Packet<?>> result = new ArrayList<>();
		for (Packet<?> p : seen) Events.immediate(p, box, players::containsKey, result);
		return result;
	}

	/** A swing in the air: no blocks are involved. */
	private List<Packet<?>> punch(ServerLevel level, ServerPlayer acting, ServerPlayer watching, Packet<? super ServerGamePacketListener> packet) {
		ChunkPos at = acting.chunkPosition();
		if (!level.getChunkSource().chunkMap.isChunkTracked(watching, at.x(), at.z())) return null;
		List<Packet<?>> seen = events = new ArrayList<>(), result = new ArrayList<>();
		packet.handle(acting.connection);
		for (Packet<?> p : seen) Events.immediate(p, null, players::containsKey, result);
		return result;
	}

	/** A connection without a network: the client's routine answers are given at once. */
	private final class Local extends Connection {
		private final int entity;

		Local(int entity) {
			super(PacketFlow.SERVERBOUND);
			this.entity = entity;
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
			if (packet instanceof ClientboundChunkBatchFinishedPacket) {
				SpeculativeServer.this.schedule(SpeculativeServer.this.wrapRunnable(() -> {
					Mirror m = players.get(entity);
					if (m != null) m.player.connection.handleChunkBatchReceived(new ServerboundChunkBatchReceivedPacket(64f));
				}));
			}
			if (events != null && entity == viewer) events.add(packet);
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
			LOG.debug("LMP: the speculative server refused an action: {}", reason.getString());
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
