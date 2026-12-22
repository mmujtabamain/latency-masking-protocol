package com.mmujtabamain.lmpnetplay.action;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Optional tail of a movement element. The LMP element length field has seven bits. */
public record BlockChange(long position, int before, int after) {
	private static final int SIZE = 16;
	public static final int LIMIT = (127 - Action.SIZE) / SIZE;

	static boolean validLength(int size) {
		return size >= Action.SIZE && size <= 127 && (size - Action.SIZE) % SIZE == 0;
	}

	public static byte[] encode(Action action, List<BlockChange> changes) {
		if (changes.isEmpty()) return action.encode();
		if (changes.size() > LIMIT) throw new IllegalArgumentException("too many block changes");
		ByteBuffer out = ByteBuffer.allocate(Action.SIZE + SIZE * changes.size()).put(action.encode());
		for (BlockChange change : changes) out.putLong(change.position).putInt(change.before).putInt(change.after);
		return out.array();
	}

	public static List<BlockChange> decode(byte[] bytes) {
		if (bytes == null || !validLength(bytes.length) || bytes.length == Action.SIZE) return List.of();
		ByteBuffer in = ByteBuffer.wrap(bytes).position(Action.SIZE);
		List<BlockChange> changes = new ArrayList<>();
		while (in.hasRemaining()) changes.add(new BlockChange(in.getLong(), in.getInt(), in.getInt()));
		return changes;
	}
}
