package com.mmujtabamain.lmpnetplay.bot;

import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.lmp.CoreClient;
import com.mmujtabamain.lmpnetplay.speculative.Actor;
import com.mmujtabamain.lmpnetplay.speculative.Events;
import com.mmujtabamain.lmpnetplay.speculative.Speculation;
import com.mmujtabamain.lmpnetplay.speculative.SpeculativeServer;
import io.netty.buffer.ByteBuf;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Whole actions between two bots over a real server and a real LMP route (tools-speculative-check.sh).
 * Alice acts; Bob runs the mod's own {@link Speculation} and hidden server, with a map as his world.
 * After each action his world must equal the real server's, and nothing may be played twice.
 */
public final class SpeculativeCheck implements Speculation.Game {
	private static final int X = 200, Y = -60, Z = 200;
	private final LmpBot alice = new LmpBot("Alice"), bob = new LmpBot("Bob");
	private final SpeculativeServer server;
	private final Speculation speculation;
	private final StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> codec;
	/** What Bob sees, and what the real server alone has told him. */
	private final Map<BlockPos, BlockState> world = new HashMap<>(), real = new HashMap<>();
	/** Everything Bob saw or heard, in order: "early …" or "real …". */
	private final List<String> log = new ArrayList<>();
	private ItemStack hand = ItemStack.EMPTY;
	private GameType mode = GameType.CREATIVE;
	/** No delay: the real server may answer first, so only the end state and repeats count. */
	private boolean racing;
	private int sequence = 1, failures, repeated;
	private long acted;
	private double early = -1, first = -1;

	private SpeculativeCheck() throws Exception {
		server = SpeculativeServer.start();
		codec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(server.registryAccess())).codec();
		speculation = new Speculation(this, () -> server.alive() ? server : null);
		bob.screen = speculation;
		bob.game = this::fromServer;
	}

	public static void main(String[] args) throws Exception {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		int exit = 1;
		try {
			SpeculativeCheck c = new SpeculativeCheck();
			c.run();
			exit = c.failures == 0 ? 0 : 1;
			System.out.println("LMP speculative check: " + (exit == 0 ? "PASS" : c.failures + " FAILED"));
		} catch (Throwable t) {
			t.printStackTrace(System.out);
		}
		System.out.flush();
		Runtime.getRuntime().halt(exit);
	}

	// ----------------------------------------------------------------------------------------
	// Bob's game.

	private static BlockState ground(BlockPos p) {
		return (p.getY() == Y - 1 ? Blocks.GRASS_BLOCK : p.getY() < Y - 1 ? Blocks.DIRT : Blocks.AIR).defaultBlockState();
	}

	@Override
	public void execute(Runnable task) {
		bob.tasks.add(task);
	}

	@Override
	public ResourceKey<Level> dimension() {
		return Level.OVERWORLD;
	}

	private static Actor actor(int id, String name, GameType mode, Action pose, ItemStack hand) {
		return new Actor(id, name, UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8)), mode, pose, hand, ItemStack.EMPTY);
	}

	@Override
	public Actor viewer() {
		return bob.entity == 0 ? null : actor(bob.entity, "Bob", GameType.CREATIVE, new Action(bob.x, bob.y, bob.z, 0, 0, 0, Action.ON_GROUND), ItemStack.EMPTY);
	}

	@Override
	public Actor player(long publisher) {
		CoreClient.Publisher p = bob.lmp.publisher(publisher);
		Action a = p == null ? null : Action.decode(p.elementAt(p.newest));
		return a == null || alice.entity == 0 ? null : actor(alice.entity, "Alice", mode, a, hand);
	}

	@Override
	public Collection<Actor> others() {
		List<Actor> all = new ArrayList<>();
		for (CoreClient.Publisher p : bob.lmp.publishers()) if (player(p.session) != null) all.add(player(p.session));
		return all;
	}

	@Override
	public BlockState blockAt(BlockPos pos) {
		return world.getOrDefault(pos.immutable(), ground(pos));
	}

	@Override
	public boolean mayShow(BlockPos pos) {
		return true;
	}

	@Override
	public void show(BlockPos pos, BlockState state) {
		world.put(pos.immutable(), state);
		note("early", "block " + pos.toShortString() + " = " + state);
	}

	@Override
	public Runnable play(Packet<?> event) {
		note("early", Events.key(event));
		return Speculation.NOTHING;
	}

	@Override
	public Packet<?> swing(long publisher) {
		throw new IllegalStateException("the hidden server runs");
	}

	private void note(String from, String what) {
		double ms = (System.nanoTime() - acted) / 1e6;
		if (from.equals("early") && early < 0) early = ms;
		if (!from.equals("early") && first < 0) first = ms;
		log.add(String.format(Locale.ROOT, "%5.1f ms %-5s %s", ms, from, what));
	}

	/** The mod's packet hook, for the packets it could concern. */
	private void fromServer(ByteBuf frame) {
		Packet<?> p;
		try {
			p = codec.decode(frame);
		} catch (RuntimeException e) {
			return; // another mod's housekeeping
		}
		switch (p) {
			case ClientboundBlockUpdatePacket b -> verified(b.getPos(), b.getBlockState());
			case ClientboundSectionBlocksUpdatePacket s -> s.runUpdates(this::verified);
			default -> {
				String key = Events.key(p);
				if (key == null) return;
				if (speculation.seen(p)) {
					repeated++;
					note("same", key);
				} else {
					note("real", key);
				}
			}
		}
	}

	private void verified(BlockPos at, BlockState state) {
		BlockPos pos = at.immutable();
		real.put(pos, state);
		world.put(pos, speculation.truth(pos, state));
		note("real", "block " + pos.toShortString() + " = " + state);
	}

	// ----------------------------------------------------------------------------------------

	private void ticks(int n) throws Exception {
		for (int i = 0; i < n; i++) {
			long next = System.nanoTime() + 50_000_000L;
			speculation.tick();
			alice.tick(alice.x, alice.z, 0);
			bob.tick(bob.x, bob.z, 0);
			while (System.nanoTime() < next) {
				alice.drain();
				bob.drain();
				Thread.sleep(1);
			}
		}
	}

	private void command(String... lines) throws Exception {
		try (FileWriter w = new FileWriter("../server-console", true)) {
			for (String l : lines) w.write(l + "\n");
		}
	}

	private static BlockPos at(int dx, int dy, int dz) {
		return new BlockPos(X + dx, Y + dy, Z + dz);
	}

	private void hold(ItemStack stack) throws Exception {
		hand = stack;
		command("item replace entity Alice weapon.mainhand with " + (stack.isEmpty() ? "air" : BuiltInRegistries.ITEM.getKey(stack.getItem())));
		ticks(6);
	}

	private void dig(ServerboundPlayerActionPacket.Action action, BlockPos pos) {
		alice.act(new ServerboundPlayerActionPacket(action, pos, Direction.UP, sequence++));
	}

	private void use(BlockPos pos, Direction face) {
		alice.act(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false), sequence++));
	}

	private interface Step {
		void run() throws Exception;
	}

	/** @param expect what Bob must see or hear early; empty: nothing may be early */
	private void action(String name, Step act, String... expect) throws Exception {
		action(name, act, 12, expect);
	}

	private void action(String name, Step act, int wait, String... expect) throws Exception {
		log.clear();
		early = first = -1;
		int before = alice.lmp == null ? 0 : bob.completed;
		acted = System.nanoTime();
		act.run();
		ticks(wait);
		List<String> problems = new ArrayList<>();
		for (String e : expect) if (!racing && log.stream().noneMatch(l -> l.contains("early") && l.contains(e))) problems.add("not early: " + e);
		if (expect.length == 0 && early >= 0) problems.add("shown although refused");
		// Every early event must be answered by one of the server's that was not played again. (More of
		// the same may follow: vanilla repeats an open chest's event every few ticks.)
		Map<String, Integer> left = new HashMap<>();
		for (String l : log) {
			String[] w = l.trim().split(" +", 4);
			if (w[3].startsWith("block ") && !w[3].startsWith("block event")) continue;
			if (w[2].equals("early")) left.merge(w[3], 1, Integer::sum);
			if (w[2].equals("same")) left.merge(w[3], -1, Integer::sum);
		}
		left.forEach((k, v) -> {
			if (v != 0) problems.add("not matched with the server's: " + k);
		});
		world.forEach((p, s) -> {
			if (s != real.getOrDefault(p, ground(p))) problems.add("Bob's world differs at " + p.toShortString() + ": " + s);
		});
		if (!speculation.idle()) problems.add("something is still pending");
		if (bob.completed == before) problems.add("nothing was completed");
		if (!problems.isEmpty()) failures++;
		System.out.printf(Locale.ROOT, "  %-5s %-34s early %5.1f ms, server %5.1f ms%n", problems.isEmpty() ? "ok" : "FAIL", name, early, first);
		if (!problems.isEmpty()) {
			problems.forEach(p -> System.out.println("  FAIL    " + p));
			log.forEach(l -> System.out.println("  FAIL      " + l));
		}
	}

	private void run() throws Exception {
		alice.connect("127.0.0.1", 25565);
		bob.connect("127.0.0.1", 25565);
		for (int i = 0; i < 200 && !(alice.positioned && bob.positioned); i++) ticks(1);
		command("gamerule spawn_mobs false", "gamerule random_tick_speed 0", "tp Alice 200.5 -60 200.5 0 0", "tp Bob 204.5 -60 200.5 0 0");
		ticks(30);
		command("fill 184 -60 184 216 -45 216 air", "fill 184 -61 184 216 -61 216 grass_block", "fill 184 -64 184 216 -62 216 dirt",
			"kill @e[type=!player]", "gamemode creative Alice", "gamemode creative Bob");
		ticks(30);
		world.clear();
		real.clear();
		for (int i = 0; i < 400 && (alice.lmp.grants().isEmpty() || bob.lmp.publishers().isEmpty()); i++) ticks(1);
		ticks(20);

		System.out.println("  ok    -- the server answers at once: whoever is first, nothing twice");
		racing = true;
		actions();
		System.out.println("  ok    -- the server takes 150 ms: everything shows before it answers");
		racing = false;
		mode = GameType.CREATIVE;
		command("gamemode creative Alice", "fill 184 -60 184 216 -45 216 air", "fill 184 -61 184 216 -61 216 grass_block", "config server processingDelayMs 150");
		ticks(30);
		long late = speculation.late;
		actions();
		command("config server processingDelayMs 0");
		if (speculation.late != late || speculation.unknown != 0) failures++;
		// The other checks walk here: leave nothing in their way.
		command("gamemode creative Alice", "fill 184 -60 184 216 -45 216 air", "fill 184 -61 184 216 -61 216 grass_block", "kill @e[type=!player]");
		ticks(10);
		System.out.printf("  shown early %d, too late %d, unknown %d, matched %d, corrected %d%n", speculation.shown, speculation.late, speculation.unknown,
			speculation.matched(), speculation.corrected());
		alice.close();
		bob.close();
		server.close();
		server.getRunningThread().join(TimeUnit.SECONDS.toMillis(5));
	}

	private void actions() throws Exception {
		var start = ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK;
		var stop = ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK;
		action("break grass", () -> dig(start, at(1, -1, 1)), "level event 2001", "= Block{minecraft:air}");
		hold(new ItemStack(Items.STONE));
		action("place stone", () -> use(at(1, -1, 2), Direction.UP), "sound minecraft:block.stone.place", "swing", "= Block{minecraft:stone}");
		hold(new ItemStack(Items.BEDROCK));
		action("place bedrock", () -> use(at(-1, -1, 2), Direction.UP), "sound", "= Block{minecraft:bedrock}");
		action("break bedrock", () -> dig(start, at(-1, 0, 2)), "level event 2001", "= Block{minecraft:air}");
		action("break, out of reach", () -> dig(start, at(-9, -1, 9)));
		hold(new ItemStack(Items.STONE));
		action("place three quickly", () -> {
			for (int i = 0; i < 3; i++) use(at(2, i - 1, 2), Direction.UP);
		}, "202, -58", "= Block{minecraft:stone}");
		action("place and break at once", () -> {
			use(at(3, -1, 2), Direction.UP);
			dig(start, at(3, 0, 2));
		}, "= Block{minecraft:stone}", "= Block{minecraft:air}");
		hold(ItemStack.EMPTY);
		command("setblock 202 -60 198 oak_door[half=lower]", "setblock 202 -59 198 oak_door[half=upper]",
			"setblock 200 -60 202 lever[face=floor,facing=north]", "setblock 200 -60 203 redstone_lamp",
			"setblock 197 -60 202 sticky_piston[facing=up]", "setblock 197 -59 202 stone", "setblock 198 -60 202 lever[face=floor,facing=north]",
			"setblock 201 -60 199 chest");
		ticks(6);
		action("open a door", () -> use(at(2, 0, -2), Direction.NORTH), "open=true", "sound");
		action("lever and lamp", () -> use(at(0, 0, 2), Direction.UP), "lit=true", "powered=true", "sound");
		action("lever and piston", () -> use(at(-2, 0, 2), Direction.UP), 16, "block event minecraft:sticky_piston");
		action("open a chest", () -> use(at(1, 0, -1), Direction.UP), "block event minecraft:chest");
		action("punch", () -> alice.punch(), "swing");
		command("gamemode survival Alice", "setblock 201 -60 201 glass");
		mode = GameType.SURVIVAL;
		ticks(8);
		action("survival: dig glass", () -> {
			dig(start, at(1, 0, 1));
			alice.punch();
			ticks(12);
			acted = System.nanoTime();
			early = first = -1;
			dig(stop, at(1, 0, 1));
		}, "level event 2001", "= Block{minecraft:air}");
		// The real server knows something Bob was not told: its block must win.
		command("setblock 199 -60 198 stone");
		ticks(4);
		world.put(at(-1, 0, -2), Blocks.AIR.defaultBlockState());
		real.put(at(-1, 0, -2), Blocks.AIR.defaultBlockState());
		mode = GameType.CREATIVE;
		command("gamemode creative Alice");
		hold(new ItemStack(Items.DIRT));
		log.clear();
		use(at(-1, -1, -2), Direction.UP);
		ticks(14);
		boolean undone = world.get(at(-1, 0, -2)) == Blocks.AIR.defaultBlockState() && speculation.idle();
		System.out.println((undone ? "  ok    " : "  FAIL  ") + "a refused block is taken back");
		if (!undone) failures++;
	}
}
