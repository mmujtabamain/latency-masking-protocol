package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.action.Action;
import com.mmujtabamain.lmpnetplay.action.BlockChange;
import com.mmujtabamain.lmpnetplay.lmp.LmpClient;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/** Client-thread journal of vanilla's speculative world writes. No peer can commit a block. */
public final class BlockPredictions {
	private record Pending(LmpClient.Publisher source, long sequence, long deadline, BlockState before, BlockState after) {}
	private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;
	private static final Map<BlockPos, Pending> pending = new HashMap<>();
	private static final Map<LmpClient.Publisher, Long> seen = new WeakHashMap<>();
	private static final List<BlockChange> outgoing = new ArrayList<>();
	private static final Set<BlockPos> local = new HashSet<>();
	private static ClientLevel world;

	private BlockPredictions() {}

	static void reset(ClientLevel level) {
		world = level;
		pending.clear();
		seen.clear();
		outgoing.clear();
		local.clear();
	}

	public static void capture(ClientLevel level, BlockPos pos, BlockState before, BlockState after) {
		if (level != world || !ClientSide.config.lmp) return;
		local.add(pos.immutable());
		if (before == after || before.hasBlockEntity() || after.hasBlockEntity() || outgoing.size() >= BlockChange.LIMIT) return;
		outgoing.add(new BlockChange(pos.asLong(), Block.getId(before), Block.getId(after)));
	}

	static boolean changed() { return !outgoing.isEmpty(); }

	static byte[] drain(Action action) {
		byte[] data = BlockChange.encode(action, outgoing);
		outgoing.clear();
		return data;
	}

	public static void beforeLocal(ClientLevel level, BlockPos pos) {
		if (level == world) restore(pos, pending.remove(pos));
	}

	public static void localSettled(ClientLevel level, BlockPos pos) {
		if (level == world) local.remove(pos);
	}

	public static void verified(ClientLevel level, BlockPos pos) {
		// Vanilla applies this value. A matching state already in the chunk is a no-op.
		if (level == world) pending.remove(pos);
	}

	public static void unload(ClientLevel level, LevelChunk chunk) {
		if (level != world) return;
		pending.keySet().removeIf(chunk.getPos()::contains);
		local.removeIf(chunk.getPos()::contains);
	}

	private static void restore(BlockPos pos, Pending edit) {
		if (edit != null && world.hasChunkAt(pos) && world.getBlockState(pos) == edit.after)
			world.setServerVerifiedBlockState(pos, edit.before, FLAGS);
	}

	static void reconcile(ClientLevel level, LmpClient core, long now) {
		if (level != world) reset(level);
		if (core == null) outgoing.clear();
		for (var it = pending.entrySet().iterator(); it.hasNext();) {
			var entry = it.next();
			Pending edit = entry.getValue();
			if (core != null && core.publisher(edit.source.session) == edit.source &&
				edit.source.coverage < edit.sequence && now < edit.deadline) continue;
			BlockPos pos = entry.getKey();
			it.remove();
			restore(pos, edit);
		}
	}

	static void receive(RemotePlayer player, LmpClient.Publisher source, long expiry) {
		if (seen.getOrDefault(source, 0L) >= source.newest) return;
		seen.put(source, source.newest);
		for (BlockChange change : BlockChange.decode(source.elementAt(source.newest))) {
			BlockPos pos = BlockPos.of(change.position());
			if (change.after() < 0 || pending.size() >= 256 || local.contains(pos) || pending.containsKey(pos) ||
				!pos.closerToCenterThan(player.position(), 8) || !world.hasChunkAt(pos) ||
				!world.getWorldBorder().isWithinBounds(pos)) continue;
			BlockState before = world.getBlockState(pos);
			BlockState after = Block.BLOCK_STATE_REGISTRY.byId(change.after());
			if (Block.getId(before) != change.before() || after == null || before == after ||
				before.hasBlockEntity() || after.hasBlockEntity() || before.getDestroySpeed(world, pos) < 0 ||
				after.getDestroySpeed(world, pos) < 0) continue;
			if (!after.isAir() && !world.isUnobstructed(after, pos, net.minecraft.world.phys.shapes.CollisionContext.empty())) continue;
			if (world.setBlock(pos, after, FLAGS))
				pending.put(pos, new Pending(source, source.newest, source.newestArrived + expiry, before, after));
		}
	}
}
