package com.mmujtabamain.lmpnetplay.speculative;

import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The blocks around an action as the viewer's client has them now, everyone's changes included. This
 * is all the world the hidden server gets: nothing is generated, and no chunk travels over LMP.
 */
public record BlockBox(BlockPos min, BlockState[] states) {
	public static final int SIDE = 12, UP = 8;
	private static final int XZ = 2 * SIDE + 1, Y = 2 * UP + 1;

	/** @param at the client's block, or null outside loaded chunks. Null when the middle is not loaded. */
	public static BlockBox around(BlockPos center, Function<BlockPos, BlockState> at) {
		if (at.apply(center) == null) return null;
		BlockPos min = center.offset(-SIDE, -UP, -SIDE);
		BlockState[] states = new BlockState[XZ * XZ * Y];
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		int i = 0;
		for (int y = 0; y < Y; y++) for (int z = 0; z < XZ; z++) for (int x = 0; x < XZ; x++) {
			states[i++] = at.apply(p.set(min.getX() + x, min.getY() + y, min.getZ() + z));
		}
		return new BlockBox(min, states);
	}

	public interface Visitor {
		void visit(BlockPos pos, BlockState state);
	}

	/** Every known block; the position is reused between calls. */
	public void forEach(Visitor visitor) {
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		int i = 0;
		for (int y = 0; y < Y; y++) for (int z = 0; z < XZ; z++) for (int x = 0; x < XZ; x++) {
			BlockState s = states[i++];
			if (s != null) visitor.visit(p.set(min.getX() + x, min.getY() + y, min.getZ() + z), s);
		}
	}

	/** Whether a change here had real neighbours to work with: the outermost layer does not. */
	public boolean inside(BlockPos pos) {
		int x = pos.getX() - min.getX(), y = pos.getY() - min.getY(), z = pos.getZ() - min.getZ();
		return x > 0 && x < XZ - 1 && y > 0 && y < Y - 1 && z > 0 && z < XZ - 1;
	}
}
