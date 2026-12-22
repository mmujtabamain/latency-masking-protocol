package com.mmujtabamain.lmpnetplay.action;

import java.nio.ByteBuffer;

/**
 * The fixed prefix of a player's visible actions, the element of the COVERED movement stream: position,
 * look, head yaw, pose flags and an arm-swing counter. 40 bytes, big-endian (spec 10.3).
 * An optional BlockChange tail carries vanilla predicted writes for this sequence.
 */
public record Action(double x, double y, double z, float yRot, float xRot, float headYRot, int flags, int swings) {
	public static final int SIZE = 40;
	public static final int ON_GROUND = 1;
	public static final int SNEAKING = 2;
	public static final int SPRINTING = 4;
	public static final int SWIMMING = 8;
	public static final int FALL_FLYING = 16;

	public byte[] encode() {
		ByteBuffer b = ByteBuffer.allocate(SIZE);
		b.putDouble(x).putDouble(y).putDouble(z).putFloat(yRot).putFloat(xRot).putFloat(headYRot);
		b.put((byte) flags).put((byte) swings).putShort((short) 0);
		return b.array();
	}

	/** Decodes an element; null when it is not one, or holds a non-finite number. */
	public static Action decode(byte[] bytes) {
		if (bytes == null || !BlockChange.validLength(bytes.length)) return null;
		ByteBuffer b = ByteBuffer.wrap(bytes);
		Action a = new Action(b.getDouble(), b.getDouble(), b.getDouble(), b.getFloat(), b.getFloat(), b.getFloat(),
			b.get() & 0xFF, b.get() & 0xFF);
		if (!Double.isFinite(a.x) || !Double.isFinite(a.y) || !Double.isFinite(a.z) || !Float.isFinite(a.yRot) ||
			!Float.isFinite(a.xRot) || !Float.isFinite(a.headYRot)) return null;
		return a;
	}

	public static boolean sameAngle(float a, float b, float tolerance) {
		return Math.abs(Math.IEEEremainder((double) a - b, 360)) <= tolerance;
	}

	public boolean matches(double x, double y, double z, float yaw, float pitch, double distance, float angle) {
		return Math.abs(this.x - x) <= distance && Math.abs(this.y - y) <= distance && Math.abs(this.z - z) <= distance
			&& sameAngle(yRot, yaw, angle) && sameAngle(xRot, pitch, angle);
	}

	public boolean has(int flag) {
		return (flags & flag) != 0;
	}
}
