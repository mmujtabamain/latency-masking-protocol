package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.speculative.Actor;
import com.mmujtabamain.lmpnetplay.speculative.BlockBox;
import com.mmujtabamain.lmpnetplay.speculative.Carried;
import com.mmujtabamain.lmpnetplay.speculative.Events;
import com.mmujtabamain.lmpnetplay.speculative.SpeculativeServer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Checks the hidden server inside the real game client, with every mod's hooks in place, before
 * the client opens its window (-Dlmp.selftest=true, tools-client-check.sh). Ends the process.
 */
final class SelfTest {
	private static final BlockPos FLOOR = new BlockPos(100, -61, 100);
	private static final Map<BlockPos, BlockState> world = new HashMap<>();
	private static SpeculativeServer server;
	private static int failures;

	private SelfTest() {}

	static void run() {
		int exit = 1;
		try {
			test();
			exit = failures == 0 ? 0 : 1;
		} catch (Throwable t) {
			t.printStackTrace(System.out);
		}
		System.out.println("LMP client check: " + (exit == 0 ? "PASS" : "FAILED"));
		System.out.flush();
		Runtime.getRuntime().halt(exit);
	}

	private static BlockState at(BlockPos p) {
		return world.getOrDefault(p.immutable(), p.getY() == FLOOR.getY() ? Blocks.GRASS_BLOCK.defaultBlockState()
			: p.getY() < FLOOR.getY() ? Blocks.DIRT.defaultBlockState() : Blocks.AIR.defaultBlockState());
	}

	private static Actor player(int id, String name, double dx, ItemStack hand) {
		return new Actor(id, name, new UUID(7, id), GameType.CREATIVE,
			new Action(FLOOR.getX() + 0.5 + dx, FLOOR.getY() + 1, FLOOR.getZ() + 0.5, 0, 0, 0, Action.ON_GROUND), hand, ItemStack.EMPTY);
	}

	private static List<Packet<?>> act(BlockPos where, ItemStack hand, Packet<ServerGamePacketListener> packet) throws Exception {
		Actor bob = player(2, "Bob", 4, ItemStack.EMPTY);
		CompletableFuture<List<Packet<?>>> result = new CompletableFuture<>();
		BlockBox box = BlockBox.around(where, SelfTest::at);
		long start = System.nanoTime();
		server.perform(Level.OVERWORLD, player(1, "Alice", 0, hand), bob, box, packet, r -> result.complete(r == null ? null : new ArrayList<>(r)));
		List<Packet<?>> events = result.get(10, TimeUnit.SECONDS);
		if (events != null) System.out.printf("  %.1f ms: %s%n", (System.nanoTime() - start) / 1e6,
			events.stream().map(p -> p instanceof ClientboundBlockUpdatePacket b ? "block " + b.getPos().toShortString() + " = " + b.getBlockState() : Events.key(p)).toList());
		return events;
	}

	private static void check(String what, boolean ok) {
		System.out.println((ok ? "  ok    " : "  FAIL  ") + what);
		if (!ok) failures++;
	}

	private static boolean block(List<Packet<?>> events, BlockPos pos, BlockState state) {
		return events != null && events.stream().anyMatch(p -> p instanceof ClientboundBlockUpdatePacket b && b.getPos().equals(pos) && b.getBlockState() == state);
	}

	private static boolean event(List<Packet<?>> events, String start) {
		return events != null && events.stream().map(Events::key).anyMatch(k -> k != null && k.startsWith(start));
	}

	private static BlockHitResult on(BlockPos pos, Direction face) {
		return new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false);
	}

	private static void test() throws Exception {
		// Applies every hook of this mod to the real client's classes now: a wrong one throws here.
		org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().audit();
		check("every hook fits the real client", true);
		var use = new ServerboundUseItemOnPacket(InteractionHand.OFF_HAND, on(FLOOR, Direction.EAST), 77);
		byte[] carried = Carried.encode(use);
		check("a carried packet arrives as it was sent", Carried.decode(carried) instanceof ServerboundUseItemOnPacket u && u.sequence() == 77 &&
			u.hand() == InteractionHand.OFF_HAND && u.hitResult().getBlockPos().equals(FLOOR) && carried.length <= com.mmujtabamain.lmpnetplay.lmp.CoreServer.MAX_OPERATION);
		check("anything else from a peer is ignored", Carried.decode(new byte[0]) == null && Carried.decode(new byte[] {9}) == null &&
			Carried.decode(new byte[] {1, 0}) == null && Carried.decode(java.util.Arrays.copyOf(carried, carried.length - 1)) == null &&
			Carried.encode(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS, FLOOR, Direction.UP, 1)) == null);
		long t = System.nanoTime();
		server = SpeculativeServer.start();
		System.out.printf("  hidden server started in %.1f s%n", (System.nanoTime() - t) / 1e9);
		check("the mod's own server side does not see it", com.mmujtabamain.lmpnetplay.server.ServerSide.core() == null);

		t = System.nanoTime();
		BlockPos dig = FLOOR.offset(1, 0, 1);
		var start = ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK;
		List<Packet<?>> events = null;
		while (events == null && System.nanoTime() - t < 20_000_000_000L) {
			events = act(dig, ItemStack.EMPTY, new ServerboundPlayerActionPacket(start, dig, Direction.UP, 1));
			if (events == null) Thread.sleep(20);
		}
		System.out.printf("  first place ready after %.2f s%n", (System.nanoTime() - t) / 1e9);
		check("breaking grass: the block and its particles", block(events, dig, Blocks.AIR.defaultBlockState()) && event(events, "level event 2001"));

		BlockPos on = FLOOR.offset(-1, 0, 1);
		for (var item : List.of(Items.STONE, Items.BEDROCK)) {
			events = act(on, new ItemStack(item), new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, on(on, Direction.UP), 2));
			check("placing " + item + ": block, sound and swing", block(events, on.above(), net.minecraft.world.level.block.Block.byItem(item).defaultBlockState()) &&
				event(events, "sound") && event(events, "swing 1"));
		}
		BlockPos lever = FLOOR.offset(0, 1, 2);
		world.put(lever, Blocks.LEVER.defaultBlockState().setValue(LeverBlock.FACE, AttachFace.FLOOR));
		world.put(lever.south(), Blocks.REDSTONE_LAMP.defaultBlockState());
		events = act(lever, ItemStack.EMPTY, new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, on(lever, Direction.UP), 3));
		check("a lever lights the lamp next to it", events != null && events.stream().filter(p -> p instanceof ClientboundBlockUpdatePacket).count() == 2);
		BlockPos far = FLOOR.offset(9, 0, 9);
		events = act(far, ItemStack.EMPTY, new ServerboundPlayerActionPacket(start, far, Direction.UP, 4));
		check("an action out of reach shows nothing", events != null && events.isEmpty());
		events = act(on, new ItemStack(Items.TNT), new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, on(on, Direction.UP), 5));
		check("a new action starts from the client's blocks, not from earlier guesses", block(events, on.above(), Blocks.TNT.defaultBlockState()));

		Runtime r = Runtime.getRuntime();
		for (int i = 0; i < 3; i++) System.gc();
		System.out.printf("  memory in use: %d MB%n", (r.totalMemory() - r.freeMemory()) >> 20);
		server.close();
		for (int i = 0; i < 100 && server.getRunningThread().isAlive(); i++) Thread.sleep(20);
		check("it stops", !server.getRunningThread().isAlive());
	}
}
