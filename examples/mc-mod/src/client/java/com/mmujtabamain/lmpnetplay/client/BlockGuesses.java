package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.speculative.Speculation;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;

/**
 * Where other players' early blocks meet vanilla's world: the real server's updates and this
 * player's own predictions both go before them. Client thread only.
 */
public final class BlockGuesses {
	private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;
	/** Where this player's own prediction waits for the server: vanilla's. */
	private static final Set<BlockPos> local = new HashSet<>();
	/** What a sign or chest replaced by a guess held on this client, should it come back. */
	private static final Map<BlockPos, CompoundTag> contents = new HashMap<>();
	private static ClientLevel world;
	static Speculation speculation;
	/** While a piston event plays: the blocks it changes, as they were. */
	static Map<BlockPos, BlockState> record;

	private BlockGuesses() {}

	/** Follows the client into another world. */
	static void enter(ClientLevel level) {
		if (level == world) return;
		world = level;
		local.clear();
		contents.clear();
		if (speculation != null) speculation.reset(false);
	}

	static boolean local(BlockPos pos) {
		return local.contains(pos);
	}

	static void show(ClientLevel level, BlockPos pos, BlockState state) {
		BlockEntity old = level.getBlockEntity(pos);
		if (old != null && !old.getBlockState().is(state.getBlock())) contents.putIfAbsent(pos, old.saveCustomOnly(level.registryAccess()));
		level.setBlock(pos, state, FLAGS);
		BlockEntity now = level.getBlockEntity(pos);
		CompoundTag kept = now == null || now == old ? null : contents.remove(pos);
		if (kept != null) now.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), kept));
	}

	// ----------------------------------------------------------------------------------------
	// ClientLevelMixin.

	public static void changing(ClientLevel level, BlockPos pos, boolean predicting) {
		if (level != world) return;
		if (record != null) record.putIfAbsent(pos.immutable(), level.getBlockState(pos));
		if (!predicting || speculation == null) return;
		// This player acts on a guessed block: their prediction starts from the server's.
		BlockState truth = speculation.release(pos);
		if (truth != null && level.getBlockState(pos) != truth) level.setServerVerifiedBlockState(pos, truth, FLAGS);
	}

	public static void predicted(ClientLevel level, BlockPos pos) {
		if (level == world) local.add(pos.immutable());
	}

	public static void settled(ClientLevel level, BlockPos pos) {
		if (level == world) local.remove(pos);
	}

	public static BlockState verified(ClientLevel level, BlockPos pos, BlockState state) {
		if (level != world || speculation == null) return state;
		contents.remove(pos);
		return speculation.truth(pos, state);
	}

	public static void replaced(ClientLevel level, LevelChunk chunk) {
		if (level != world) return;
		local.removeIf(chunk.getPos()::contains);
		contents.keySet().removeIf(chunk.getPos()::contains);
		if (speculation != null) speculation.forget(chunk.getPos()::contains);
	}
}
