package com.mmujtabamain.lmpnetplay.lmp;

import java.util.Arrays;

/**
 * One decoded LMP record. Scalar fields are kept as unsigned values in a long, in schema order;
 * a q field may use all 64 bits. The payload and the list are the p and l parts of the schema.
 */
public final class Msg {
	public MsgType type;
	public int flags;
	public final long[] f = new long[8];
	public byte[] payload = new byte[0];
	public long[] list = new long[0];

	public Msg(MsgType type, long... fields) {
		this.type = type;
		System.arraycopy(fields, 0, f, 0, Math.min(fields.length, f.length));
	}

	public Msg flags(int flags) {
		this.flags = flags;
		return this;
	}

	public Msg payload(byte[] payload) {
		this.payload = payload;
		return this;
	}

	public Msg list(long... list) {
		this.list = list;
		return this;
	}

	@Override
	public boolean equals(Object o) {
		if (!(o instanceof Msg m)) return false;
		return type == m.type && flags == m.flags && Arrays.equals(f, m.f) && Arrays.equals(payload, m.payload) &&
			Arrays.equals(list, m.list);
	}

	@Override
	public int hashCode() {
		return type.hashCode() * 31 + Arrays.hashCode(f);
	}

	@Override
	public String toString() {
		return type + Arrays.toString(Arrays.copyOf(f, type.scalarCount()));
	}
}
