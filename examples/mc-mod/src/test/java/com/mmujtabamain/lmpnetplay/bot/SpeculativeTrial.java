package com.mmujtabamain.lmpnetplay.bot;

import io.netty.buffer.ByteBuf;
import java.io.FileWriter;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * The trial behind "every client is a speculative server". Two bots join a real server. A second,
 * hidden server in this JVM is filled only from what Bob's client receives. Alice acts; her packets
 * go to both servers. What the hidden one sends Bob is compared with what the real one sends him.
 */
public final class SpeculativeTrial {
	private record Seen(long at, String key, String exact) {}

	/** Handled by movement, by the client itself, or housekeeping: no result of an action. */
	private static final Set<String> SKIP = Set.of("keep_alive", "ping", "set_time", "player_info_update", "custom_payload", "light_update",
		"level_chunk_with_light", "chunk_batch_start", "chunk_batch_finished", "set_chunk_cache_center", "forget_level_chunk", "system_chat",
		"player_position", "rotate_head", "player_abilities", "game_event", "set_default_spawn_position", "initialize_border", "login",
		"change_difficulty", "set_held_slot", "update_recipes", "recipe_book_settings", "recipe_book_add", "entity_event_self", "commands",
		"server_data", "update_advancements", "set_simulation_distance", "container_set_content", "container_set_slot", "set_player_inventory",
		"set_experience", "bundle_delimiter", "ticking_state", "ticking_step", "update_mob_effect", "waypoint", "award_stats");

	private final LmpBot alice = new LmpBot("Alice"), bob = new LmpBot("Bob");
	private static final int NEAR = 2;
	private static final int VIEW = Integer.getInteger("lmp.view", 6);
	private final int[] aliceId = {0}, bobId = {0};
	private SpeculativeServer shadow;
	private StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> in;
	private StreamCodec<ByteBuf, Packet<? super ServerGamePacketListener>> out;
	private final Queue<Object[]> real = new ConcurrentLinkedQueue<>(), guess = new ConcurrentLinkedQueue<>(), frames = new ConcurrentLinkedQueue<>();
	private final Map<String, List<String>> registryOrder = new LinkedHashMap<>();
	private final Map<Integer, String> realNames = new HashMap<>(), guessNames = new HashMap<>();
	private ServerPlayer shadowAlice, shadowBob;
	private int bx, by, bz, sequence = 1;
	private final List<Long> handling = Collections.synchronizedList(new ArrayList<>());
	private final List<Double> firstReal = new ArrayList<>(), firstGuess = new ArrayList<>(),
		blockReal = new ArrayList<>(), blockGuess = new ArrayList<>();
	private final Path console = Path.of("../server-console");

	public static void main(String[] args) throws Exception {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		int exit = 1;
		try {
			exit = new SpeculativeTrial().run();
		} catch (Throwable t) {
			t.printStackTrace(System.out);
		}
		System.out.flush();
		Runtime.getRuntime().halt(exit);
	}

	private static long used() throws InterruptedException {
		for (int i = 0; i < 3; i++) {
			System.gc();
			Thread.sleep(150);
		}
		Runtime r = Runtime.getRuntime();
		return (r.totalMemory() - r.freeMemory()) >> 20;
	}

	private void command(String... lines) throws Exception {
		try (FileWriter w = new FileWriter(console.toFile(), true)) {
			for (String l : lines) w.write(l + "\n");
		}
	}

	private void ticks(int n) throws Exception {
		for (int i = 0; i < n; i++) {
			long next = System.nanoTime() + 50_000_000L;
			alice.tick(alice.x, alice.z, 0);
			bob.tick(bob.x, bob.z, 0);
			while (System.nanoTime() < next) {
				alice.drain();
				bob.drain();
				Thread.sleep(2);
			}
		}
	}

	private void block(int dx, int dy, int dz, String state) throws Exception {
		command("setblock " + (bx + dx) + " " + (by + dy) + " " + (bz + dz) + " " + state);
	}

	private int run() throws Exception {
		long before = used(), t0 = System.nanoTime();
		Path dir = Files.createTempDirectory("lmp-speculative");
		shadow = SpeculativeServer.start(dir);
		System.out.printf("T hidden server ready in %.1f s, %d MB (before %d MB, game data included)%n", (System.nanoTime() - t0) / 1e9, used() - before, before);
		in = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(shadow.registryAccess())).codec();
		out = GameProtocols.SERVERBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(shadow.registryAccess()), new GameProtocols.Context() {
			public boolean hasInfiniteMaterials() {
				return true;
			}

			public boolean canUseCommandBlocks() {
				return false;
			}
		}).codec();

		alice.observer = (phase, frame) -> {
			if (phase == LmpBot.Phase.PLAY) loginId(frame, aliceId);
		};
		bob.observer = (phase, frame) -> {
			if (phase == LmpBot.Phase.PLAY) {
				loginId(frame, bobId);
				frames.add(new Object[] {System.nanoTime(), frame});
			} else {
				registries(frame);
			}
		};
		bob.viewDistance = VIEW;
		alice.connect("127.0.0.1", 25565);
		bob.connect("127.0.0.1", 25565);
		for (int i = 0; i < 200 && !(alice.positioned && bob.positioned); i++) ticks(1);
		// A clear, flat place of their own: grass at -61, players on -60.
		bx = 200;
		by = -60;
		bz = 200;
		command("gamerule spawn_mobs false", "gamerule random_tick_speed 0", "gamerule advance_time false", "gamerule natural_health_regeneration false", "gamerule advance_weather false",
			"tp Alice 200.5 -60 200.5 0 0", "tp Bob 204.5 -60 200.5 0 0");
		ticks(40);
		command("effect clear Alice", "effect give Bob instant_health 1 10 true", "kill @e[type=!player]", "fill 190 -60 190 214 -45 214 air", "fill 190 -61 190 214 -61 214 grass_block",
			"fill 190 -63 190 214 -62 214 dirt", "gamemode creative Alice", "gamemode creative Bob", "clear Alice", "clear Bob");
		ticks(40);
		int same = 0;
		for (var e : registryOrder.entrySet()) same += order(e.getKey()).equals(e.getValue()) ? 1 : 0;
		System.out.printf("T registries in the same order as the real server's: %d of %d%n", same, registryOrder.size());

		long chunkMs = System.nanoTime();
		int chunks = mirror(true);
		System.out.printf("T filled from Bob's packets: %d chunks in %.0f ms%n", chunks, (System.nanoTime() - chunkMs) / 1e6);
		shadowBob = shadow.on(() -> shadow.join("Bob", bobId[0], new Vec3(204.5, -60, 200.5), GameType.CREATIVE, p -> guess.add(new Object[] {System.nanoTime(), p})));
		shadowAlice = shadow.on(() -> shadow.join("Alice", aliceId[0], new Vec3(200.5, -60, 200.5), GameType.CREATIVE, p -> {}));
		ticks(60);
		mirror(true);
		System.out.printf("T memory with the world and two players: %d MB%n", used() - before);
		guess.clear();

		Map<Kind, int[]> score = new EnumMap<>(Kind.class);
		List<String> wrong = new ArrayList<>();
		String only = System.getProperty("lmp.cases", "");
		for (Case c : cases()) {
			if (!only.isEmpty() && !c.kind.name().equals(only)) continue;
			boolean ok = play(c);
			int[] n = score.computeIfAbsent(c.kind, k -> new int[2]);
			n[0]++;
			if (ok) n[1]++;
			else if (c.kind == Kind.SURE) wrong.add(c.name);
		}
		score.forEach((k, n) -> System.out.printf("T %s: same events in %d of %d cases%n", k, n[1], n[0]));
		if (!wrong.isEmpty()) System.out.println("T WRONG although the client knew enough: " + wrong);
		System.out.printf(Locale.ROOT, "T first block change after the action: hidden median %.1f ms, real median %.1f ms%n", median(blockGuess), median(blockReal));
		Collections.sort(handling);
		System.out.printf(Locale.ROOT, "T time to run one action on the hidden server: median %.2f ms, worst %.2f ms%n",
			handling.get(handling.size() / 2) / 1e6, handling.getLast() / 1e6);
		System.out.printf(Locale.ROOT, "T first event after the action: hidden median %.1f ms, real median %.1f ms%n", median(firstGuess), median(firstReal));
		System.out.printf("T memory at the end: %d MB; hidden server tick %.2f ms%n", used() - before, shadow.getAverageTickTimeNanos() / 1e6);
		alice.close();
		bob.close();
		return wrong.isEmpty() ? 0 : 1;
	}

	private static double median(List<Double> v) {
		Collections.sort(v);
		return v.isEmpty() ? Double.NaN : v.get(v.size() / 2);
	}

	private void loginId(ByteBuf frame, int[] id) {
		if (id[0] != 0) return;
		FriendlyByteBuf b = new FriendlyByteBuf(frame.duplicate());
		if ("login".equals(LmpBot.byId(GameProtocols.CLIENTBOUND_TEMPLATE.details()).get(b.readVarInt()))) id[0] = b.readInt();
	}

	private void registries(ByteBuf frame) {
		FriendlyByteBuf b = new FriendlyByteBuf(frame.duplicate());
		String name = LmpBot.byId(net.minecraft.network.protocol.configuration.ConfigurationProtocols.CLIENTBOUND_TEMPLATE.details()).get(b.readVarInt());
		if (!"registry_data".equals(name)) return;
		ClientboundRegistryDataPacket p = ClientboundRegistryDataPacket.STREAM_CODEC.decode(b);
		registryOrder.put(p.registry().identifier().toString(), p.entries().stream().map(e -> e.id().toString()).toList());
	}

	private List<String> order(String registry) {
		for (var r : shadow.registryAccess().registries().toList()) {
			if (!r.key().identifier().toString().equals(registry)) continue;
			List<String> ids = new ArrayList<>();
			for (Object v : r.value()) ids.add(((net.minecraft.core.Registry<Object>) r.value()).getKey(v).toString());
			return ids;
		}
		return List.of("missing");
	}

	/** Decodes what Bob received. {@code apply}: into the hidden world (between cases only). */
	private int mirror(boolean apply) {
		int chunks = 0;
		List<Packet<?>> mirrored = new ArrayList<>();
		for (Object[] f; (f = frames.poll()) != null; ) {
			Packet<?> p;
			try {
				p = in.decode((ByteBuf) f[1]);
			} catch (Exception e) {
				FriendlyByteBuf b = new FriendlyByteBuf(((ByteBuf) f[1]).resetReaderIndex());
				String name = LmpBot.byId(GameProtocols.CLIENTBOUND_TEMPLATE.details()).get(b.readVarInt());
				if (!SKIP.contains(name)) System.out.println("T cannot decode " + name + ": " + e);
				continue;
			}
			// Chunks are never predicted, only copied from what the server sent, and only those around the action.
			if (p instanceof ClientboundLevelChunkWithLightPacket c) {
				if (Math.max(Math.abs(c.x() - (bx >> 4)), Math.abs(c.z() - (bz >> 4))) > NEAR) continue;
				chunks++;
			}
			real.add(new Object[] {f[0], p});
			if (apply) mirrored.add(p);
		}
		if (apply && !mirrored.isEmpty()) shadow.on(() -> {
			for (Packet<?> q : mirrored) {
				shadow.mirror(q);
				if (q instanceof ClientboundSetHealthPacket h && shadowBob != null) {
					shadowBob.setHealth(h.getHealth());
					shadowBob.getFoodData().setFoodLevel(h.getFood());
					shadowBob.getFoodData().setSaturation(h.getSaturation());
				}
			}
			return null;
		});
		if (apply) real.clear();
		return chunks;
	}

	// ----------------------------------------------------------------------------------------
	// Cases.

	private interface Step {
		void run() throws Exception;
	}

	/** SURE: a client knows enough. CHANCE: vanilla rolls dice. HIDDEN: it depends on what clients are not told. */
	private enum Kind { SURE, CHANCE, HIDDEN }

	private record Case(String name, GameType mode, ItemStack hand, Step setup, Step act, int after, Kind kind) {
		Case(String name, GameType mode, ItemStack hand, Step setup, Step act, int after) {
			this(name, mode, hand, setup, act, after, Kind.SURE);
		}
	}

	private void send(Packet<ServerGamePacketListener> packet) {
		ByteBuf raw = io.netty.buffer.Unpooled.buffer();
		out.encode(raw, packet);
		FriendlyByteBuf b = new FriendlyByteBuf(raw);
		int id = b.readVarInt();
		alice.send(id, o -> o.writeBytes(raw));
		shadow.execute(() -> {
			long s = System.nanoTime();
			packet.handle(shadowAlice.connection);
			handling.add(System.nanoTime() - s);
		});
	}

	private BlockPos at(int dx, int dy, int dz) {
		return new BlockPos(bx + dx, by + dy, bz + dz);
	}

	private void dig(ServerboundPlayerActionPacket.Action action, BlockPos pos) {
		send(new ServerboundPlayerActionPacket(action, pos, Direction.UP, sequence++));
	}

	private void use(BlockPos pos, Direction face) {
		Vec3 hit = Vec3.atCenterOf(pos).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		send(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, pos, false), sequence++));
	}

	private Step mine(BlockPos pos, int ticks) {
		return () -> {
			dig(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos);
			ticks(ticks);
			dig(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos);
		};
	}

	private int entityNear(String type) {
		return realNames.entrySet().stream().filter(e -> e.getValue().equals(type)).mapToInt(Map.Entry::getKey).max().orElse(0);
	}

	private List<Case> cases() {
		GameType c = GameType.CREATIVE, s = GameType.SURVIVAL;
		ItemStack none = ItemStack.EMPTY;
		Step nothing = () -> {};
		var start = ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK;
		return List.of(
			new Case("creative: break grass", c, none, nothing, () -> dig(start, at(1, -1, 1)), 10),
			new Case("creative: place stone", c, new ItemStack(Items.STONE), nothing, () -> use(at(1, -1, 2), Direction.UP), 10),
			new Case("creative: place bedrock", c, new ItemStack(Items.BEDROCK), nothing, () -> use(at(-1, -1, 2), Direction.UP), 10),
			new Case("creative: break bedrock", c, none, () -> block(-1, 0, 2, "bedrock"), () -> dig(start, at(-1, 0, 2)), 10),
			new Case("creative: break out of reach (refused)", c, none, nothing, () -> dig(start, at(-9, -1, 9)), 10),
			new Case("open a door", c, none, () -> {
				block(2, 0, 2, "oak_door[half=lower]");
				block(2, 1, 2, "oak_door[half=upper]");
			}, () -> use(at(2, 0, 2), Direction.NORTH), 10),
			new Case("lever, wire and lamp", c, none, () -> {
				block(0, 0, 2, "lever[face=floor,facing=north]");
				block(0, 0, 3, "redstone_wire");
				block(0, 0, 4, "redstone_wire");
				block(0, 0, 5, "redstone_lamp");
			}, () -> use(at(0, 0, 2), Direction.UP), 20),
			new Case("lever off again", c, none, () -> {
				block(0, 0, 2, "lever[face=floor,facing=north,powered=true]");
				block(0, 0, 3, "redstone_wire");
				block(0, 0, 4, "redstone_lamp[lit=true]");
			}, () -> use(at(0, 0, 2), Direction.UP), 20),
			new Case("button and piston", c, none, () -> {
				block(-2, 0, 2, "sticky_piston[facing=up]");
				block(-2, 1, 2, "stone");
				block(-3, 0, 2, "stone");
				block(-3, 0, 1, "oak_button[face=wall,facing=north]");
			}, () -> use(at(-3, 0, 1), Direction.NORTH), 50),
			new Case("open and close a chest", c, none, () -> block(1, 0, 0, "chest"), () -> {
				use(at(1, 0, 0), Direction.UP);
				ticks(15);
				send(new ServerboundContainerClosePacket(1));
			}, 20),
			new Case("water bucket", c, new ItemStack(Items.WATER_BUCKET), () -> command("fill 196 -60 204 204 -60 212 air"), () -> {
				// Looks straight at the ground in front, as the client reports it.
				send(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, sequence++, 0f, 50f));
			}, 60),
			new Case("survival: dig dirt by hand", s, none, () -> {
				command("fill 190 -60 190 214 -50 214 air");
				ticks(40);
				block(1, 0, 1, "dirt");
			}, mine(at(1, 0, 1), 16), 40, Kind.CHANCE),
			new Case("survival: dig stone with a pickaxe", s, new ItemStack(Items.IRON_PICKAXE), () -> block(1, 0, 1, "stone"), mine(at(1, 0, 1), 9), 40, Kind.CHANCE),
			new Case("survival: gravel (chance)", s, new ItemStack(Items.IRON_SHOVEL), () -> block(1, 0, 1, "gravel"), mine(at(1, 0, 1), 6), 40, Kind.CHANCE),
			new Case("survival: dig glass (no drop)", s, none, () -> block(1, 0, 1, "glass"), mine(at(1, 0, 1), 10), 20),
			new Case("survival: throw an item", s, new ItemStack(Items.DIAMOND), nothing, () -> dig(ServerboundPlayerActionPacket.Action.DROP_ITEM, BlockPos.ZERO), 40, Kind.CHANCE),
			new Case("survival: throw a snowball", s, new ItemStack(Items.SNOWBALL, 4), nothing, () -> send(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, sequence++, 180f, 0f)), 80, Kind.CHANCE),
			new Case("hit a cow", s, new ItemStack(Items.IRON_SWORD), () -> {
				command("kill @e[type=!player]", "summon cow 200.5 -60 202.5");
				ticks(20);
			}, () -> send(new ServerboundAttackPacket(entityNear("cow"))), 15, Kind.CHANCE),
			new Case("hit Bob", s, new ItemStack(Items.IRON_SWORD), () -> {
				command("kill @e[type=!player]", "gamemode survival Bob", "tp Bob 200.5 -60 203.0 180 0");
				shadow.on(() -> {
					shadowBob.setGameMode(GameType.SURVIVAL);
					shadowBob.teleportTo(200.5, -60, 203.0);
					return null;
				});
				ticks(70);
			}, () -> send(new ServerboundAttackPacket(bobId[0])), 15),
			new Case("light TNT", c, new ItemStack(Items.FLINT_AND_STEEL), () -> {
				command("gamemode creative Bob");
				shadow.on(() -> {
					shadowBob.setGameMode(GameType.CREATIVE);
					return null;
				});
				block(1, 0, 3, "tnt");
				ticks(10);
			}, () -> use(at(1, 0, 3), Direction.NORTH), 100, Kind.CHANCE),
			new Case("break a chest with diamonds in it", c, none, () -> block(1, 0, 1, "chest{Items:[{Slot:0b,id:\"minecraft:diamond\",count:5}]}"),
				() -> dig(start, at(1, 0, 1)), 20, Kind.HIDDEN),
			new Case("hit Bob with a Strength effect", s, new ItemStack(Items.IRON_SWORD), () -> {
				command("gamemode survival Bob", "effect clear Bob", "effect give Alice strength 60 1 true", "tp Bob 200.5 -60 203.0 180 0");
				shadow.on(() -> {
					shadowBob.setGameMode(GameType.SURVIVAL);
					shadowBob.teleportTo(200.5, -60, 203.0);
					shadowBob.setHealth(20f);
					return null;
				});
				ticks(70);
			}, () -> send(new ServerboundAttackPacket(bobId[0])), 15, Kind.HIDDEN));
	}

	private boolean play(Case c) throws Exception {
		command("gamemode " + c.mode.getName() + " Alice");
		ticks(4);
		// Alice's hand: a normal client learns it from the equipment packet, and so does the hidden server.
		String item = BuiltInRegistries.ITEM.getKey(c.hand.getItem()).toString();
		command("item replace entity Alice weapon.mainhand with " + (c.hand.isEmpty() ? "air" : item + " " + c.hand.getCount()));
		c.setup.run();
		ticks(6);
		collectNames();
		mirror(true);
		shadow.on(() -> {
			shadowAlice.setGameMode(c.mode);
			shadowAlice.absSnapRotationTo(alice.yRot, 0f);
			return null;
		});
		ticks(c.name.startsWith("hit") ? 24 : 3);
		mirror(true);
		guess.clear();
		realNames.keySet().removeIf(k -> false);
		guessNames.putAll(realNames);

		long start = System.nanoTime();
		c.act.run();
		ticks(c.after);
		mirror(false);
		List<Seen> r = seen(real, realNames), g = seen(guess, guessNames);
		real.clear();
		guess.clear();
		Map<String, Integer> diff = new TreeMap<>(), exact = new TreeMap<>();
		for (Seen e : r) {
			diff.merge(e.key, 1, Integer::sum);
			exact.merge(e.exact, 1, Integer::sum);
		}
		for (Seen e : g) {
			diff.merge(e.key, -1, Integer::sum);
			exact.merge(e.exact, -1, Integer::sum);
		}
		diff.values().removeIf(v -> v == 0);
		exact.values().removeIf(v -> v == 0);
		if (!r.isEmpty()) firstReal.add((r.getFirst().at - start) / 1e6);
		if (!g.isEmpty()) firstGuess.add((g.getFirst().at - start) / 1e6);
		r.stream().filter(e -> e.key.startsWith("block ")).findFirst().ifPresent(e -> blockReal.add((e.at - start) / 1e6));
		g.stream().filter(e -> e.key.startsWith("block ")).findFirst().ifPresent(e -> blockGuess.add((e.at - start) / 1e6));
		if (r.isEmpty() && !c.name.contains("refused")) {
			System.out.println("T " + c.name + ": NOTHING HAPPENED on the real server, the case is broken");
			diff.put("nothing", 1);
		}
		System.out.printf(Locale.ROOT, "T %-6s %-38s real %3d  hidden %3d  %s%s%n", c.kind, c.name, r.size(), g.size(), diff.isEmpty() ? "SAME" : "DIFFERENT",
			diff.isEmpty() && !exact.isEmpty() ? " (random details differ)" : "");
		if (!diff.isEmpty()) diff.forEach((k, v) -> System.out.println("T     " + (v > 0 ? "missing " : "extra   ") + Math.abs(v) + " x " + k));
		else exact.forEach((k, v) -> System.out.println("T       " + (v > 0 ? "real   " : "hidden ") + k));
		settle();
		return diff.isEmpty();
	}

	/** After a case both worlds must agree: rebuilds the hidden one's nearby state from the real server. */
	private void settle() throws Exception {
		shadow.on(() -> {
			var level = shadow.overworld();
			List<net.minecraft.world.entity.Entity> gone = new ArrayList<>();
			level.getAllEntities().forEach(e -> {
				if (!(e instanceof ServerPlayer)) gone.add(e);
			});
			gone.forEach(net.minecraft.world.entity.Entity::discard);
			return null;
		});
		// A sealed room: nothing flows or falls in from the terrain around it.
		command("fill 189 -63 189 215 -44 215 glass outline", "kill @e[type=!player]", "fill 190 -60 190 214 -45 214 air", "fill 190 -61 190 214 -61 214 grass_block", "fill 190 -63 190 214 -62 214 dirt",
			"kill @e[type=!player]");
		ticks(6);
		mirror(true);
		// Blocks the real server never changed, but the hidden one did, are not in any packet: set the same ground.
		shadow.on(() -> {
			for (BlockPos p : BlockPos.betweenClosed(190, -63, 190, 214, -45, 214)) {
				BlockState state = (p.getY() == -61 ? net.minecraft.world.level.block.Blocks.GRASS_BLOCK
					: p.getY() < -61 ? net.minecraft.world.level.block.Blocks.DIRT : net.minecraft.world.level.block.Blocks.AIR).defaultBlockState();
				shadow.setBlock(p.immutable(), state);
			}
			return null;
		});
	}

	// ----------------------------------------------------------------------------------------
	// Making two packets comparable.

	private void collectNames() {
		List<Object[]> kept = new ArrayList<>(frames);
		for (Object[] f : kept) {
			try {
				if (in.decode(((ByteBuf) f[1]).duplicate()) instanceof ClientboundAddEntityPacket p) name(realNames, p);
			} catch (Exception ignored) {
				// housekeeping of another mod
			}
		}
	}

	private static void name(Map<Integer, String> names, ClientboundAddEntityPacket p) {
		names.put(p.getId(), BuiltInRegistries.ENTITY_TYPE.getKey(p.getType()).getPath());
	}

	private String who(Map<Integer, String> names, int id) {
		return id == aliceId[0] ? "Alice" : id == bobId[0] ? "Bob" : names.getOrDefault(id, "entity");
	}

	private static int field(Object packet, String name) {
		for (Class<?> k = packet.getClass(); k != null; k = k.getSuperclass()) {
			try {
				Field f = k.getDeclaredField(name);
				f.setAccessible(true);
				return f.getInt(packet);
			} catch (NoSuchFieldException e) {
				// in the superclass
			} catch (IllegalAccessException e) {
				throw new IllegalStateException(e);
			}
		}
		return -1;
	}

	private Packet<?> wire(Packet<?> p) {
		if (p instanceof BundlePacket<?>) return p;
		ByteBuf b = io.netty.buffer.Unpooled.buffer();
		@SuppressWarnings("unchecked") Packet<? super ClientGamePacketListener> q = (Packet<? super ClientGamePacketListener>) p;
		out(b, q);
		return in.decode(b);
	}

	private void out(ByteBuf b, Packet<? super ClientGamePacketListener> q) {
		in.encode(b, q);
	}

	private List<Seen> seen(Collection<Object[]> packets, Map<Integer, String> names) {
		List<Seen> result = new ArrayList<>();
		Set<String> motion = new HashSet<>();
		for (Object[] e : packets) add((long) e[0], packets == guess ? wire((Packet<?>) e[1]) : (Packet<?>) e[1], names, result, motion);
		return result;
	}

	private void add(long at, Packet<?> packet, Map<Integer, String> n, List<Seen> to, Set<String> motion) {
		if (packet instanceof BundlePacket<?> bundle) {
			bundle.subPackets().forEach(p -> add(at, wire(p), n, to, motion));
			return;
		}
		String type = packet.type().id().getPath();
		if (SKIP.contains(type)) return;
		String key, more = "";
		switch (packet) {
			case ClientboundBlockUpdatePacket p -> key = "block " + p.getPos().toShortString() + " = " + p.getBlockState();
			case ClientboundSectionBlocksUpdatePacket p -> {
				p.runUpdates((pos, state) -> {
					String k = "block " + pos.toShortString() + " = " + state;
					to.add(new Seen(at, k, k));
				});
				return;
			}
			case ClientboundSoundPacket p -> {
				key = "sound " + p.getSound().getRegisteredName() + " volume " + p.getVolume();
				more = String.format(Locale.ROOT, " at %.1f %.1f %.1f pitch %.3f", p.getX(), p.getY(), p.getZ(), p.getPitch());
			}
			case ClientboundSoundEntityPacket p -> key = "sound " + p.getSound().getRegisteredName() + " from " + who(n, p.getId());
			case ClientboundLevelEventPacket p -> key = "level event " + p.getType() + " " + p.getPos().toShortString() + " data " + p.getData();
			case ClientboundBlockEventPacket p -> key = "block event " + p.getBlock() + " " + p.getPos().toShortString() + " " + field(p, "b0") + "," + field(p, "b1");
			case ClientboundBlockDestructionPacket p -> key = "cracks " + p.getPos().toShortString() + " stage " + p.getProgress();
			case ClientboundSwingAnimationPacket p -> key = "swing " + who(n, p.entityId()) + " " + p.hand();
			case ClientboundEntityEventPacket p -> key = "entity event " + who(n, field(p, "entityId")) + " " + p.getEventId();
			case ClientboundDamageEventPacket p -> key = "damage " + who(n, p.entityId()) + " " + p.sourceType().getRegisteredName() + " by " + who(n, p.sourceCauseId() - 1);
			case ClientboundHurtAnimationPacket p -> key = "hurt animation " + who(n, p.id());
			case ClientboundSetHealthPacket p -> key = "Bob's health " + p.getHealth();
			case ClientboundLevelParticlesPacket p -> {
				key = "particles " + BuiltInRegistries.PARTICLE_TYPE.getKey(p.particle().getType()) + " x" + p.count();
				more = String.format(Locale.ROOT, " at %.1f %.1f %.1f", p.x(), p.y(), p.z());
			}
			case ClientboundAddEntityPacket p -> {
				name(n, p);
				key = "new " + who(n, p.getId());
				more = String.format(Locale.ROOT, " at %.2f %.2f %.2f", p.getX(), p.getY(), p.getZ());
			}
			case ClientboundSetEntityDataPacket p -> {
				StringBuilder b = new StringBuilder("data " + who(n, p.id()));
				p.packedItems().stream().sorted(Comparator.comparingInt(v -> v.id())).forEach(v -> b.append(' ').append(v.id()).append('=').append(v.value()));
				key = b.toString();
			}
			case ClientboundSetEntityMotionPacket p -> {
				key = "motion " + who(n, p.id());
				more = String.format(Locale.ROOT, " %.2f %.2f %.2f", p.movement().x, p.movement().y, p.movement().z);
			}
			case ClientboundRemoveEntitiesPacket p -> {
				p.entityIds().forEach((java.util.function.IntConsumer) id -> to.add(new Seen(at, "removed " + who(n, id), "removed " + who(n, id))));
				return;
			}
			case ClientboundTakeItemEntityPacket p -> key = who(n, p.playerId()) + " picks up " + who(n, p.itemId()) + " x" + p.amount();
			case ClientboundSetEquipmentPacket p -> key = "equipment " + who(n, p.getEntity()) + " " + p.getSlots();
			case ClientboundExplodePacket p -> key = "explosion radius " + p.radius() + " blocks " + p.blockCount();
			default -> {
				int id = Math.max(field(packet, "entityId"), field(packet, "id"));
				if (id >= 0 && type.contains("entity")) {
					// How often a moving thing is updated depends on tick timing: that it moves is what counts.
					key = "moves " + who(n, id);
					if (id == aliceId[0] || id == bobId[0] || !motion.add(key)) return;
				} else {
					key = type;
				}
			}
		}
		to.add(new Seen(at, key, key + more));
	}
}
