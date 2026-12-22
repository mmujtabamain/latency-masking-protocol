package com.mmujtabamain.lmpnetplay.lmp;

import java.util.Arrays;

/**
 * The record codec of docs/spec/lmp.md section 3: envelope (type u8, flags u8, body length u16),
 * then the body laid out by the type's schema, big-endian. Decoding rejects anything malformed,
 * on the wrong channel, oversized or with trailing bytes.
 */
public final class Codec {
	private Codec() {}

	/** Encodes {@code m}; returns null when a field does not fit its width or the record is too large. */
	public static byte[] encode(Msg m) {
		if (m.type == null || m.type == MsgType.NONE) return null;
		byte[] out = new byte[Lmp.PACKET_CEILING];
		int at = Lmp.ENVELOPE;
		int field = 0;
		for (char letter : m.type.schema.toCharArray()) {
			switch (letter) {
				case 'b' -> {
					long v = m.f[field++];
					if (Long.compareUnsigned(v, 0xFF) > 0 || at + 1 > out.length) return null;
					out[at++] = (byte) v;
				}
				case 'h' -> {
					long v = m.f[field++];
					if (Long.compareUnsigned(v, 0xFFFF) > 0 || at + 2 > out.length) return null;
					at = put(out, at, v, 2);
				}
				case 'w' -> {
					long v = m.f[field++];
					if (Long.compareUnsigned(v, 0xFFFF_FFFFL) > 0 || at + 4 > out.length) return null;
					at = put(out, at, v, 4);
				}
				case 'q' -> {
					if (at + 8 > out.length) return null;
					at = put(out, at, m.f[field++], 8);
				}
				case 'p' -> {
					byte[] p = m.payload == null ? new byte[0] : m.payload;
					if (p.length > Lmp.MAX_PAYLOAD || at + 2 + p.length > out.length) return null;
					at = put(out, at, p.length, 2);
					System.arraycopy(p, 0, out, at, p.length);
					at += p.length;
				}
				case 'l' -> {
					long[] l = m.list == null ? new long[0] : m.list;
					if (l.length > Lmp.MAX_LIST || at + 1 + 8 * l.length > out.length) return null;
					out[at++] = (byte) l.length;
					for (long v : l) at = put(out, at, v, 8);
				}
				default -> {
					return null;
				}
			}
		}
		if (at > Lmp.PACKET_CEILING || at - Lmp.ENVELOPE > 0xFFFF || (m.flags & ~0xFF) != 0) return null;
		out[0] = (byte) m.type.code();
		out[1] = (byte) m.flags;
		put(out, 2, at - Lmp.ENVELOPE, 2);
		return Arrays.copyOf(out, at);
	}

	/** Decodes a record received on {@code channel}, or returns null when it must be rejected. */
	public static Msg decode(byte[] bytes, int channel) {
		if (bytes.length < Lmp.ENVELOPE || bytes.length > Lmp.PACKET_CEILING) return null;
		MsgType type = MsgType.of(bytes[0] & 0xFF);
		if (type == null || type.channel != channel) return null;
		int body = (int) get(bytes, 2, 2);
		if (body != bytes.length - Lmp.ENVELOPE) return null;
		Msg m = new Msg(type);
		m.flags = bytes[1] & 0xFF;
		int at = Lmp.ENVELOPE;
		int field = 0;
		for (char letter : type.schema.toCharArray()) {
			int width = switch (letter) {
				case 'b' -> 1;
				case 'h' -> 2;
				case 'w' -> 4;
				case 'q' -> 8;
				default -> 0;
			};
			if (width > 0) {
				if (at + width > bytes.length) return null;
				m.f[field++] = get(bytes, at, width);
				at += width;
			} else if (letter == 'p') {
				if (at + 2 > bytes.length) return null;
				int length = (int) get(bytes, at, 2);
				at += 2;
				if (length > Lmp.MAX_PAYLOAD || at + length > bytes.length) return null;
				m.payload = Arrays.copyOfRange(bytes, at, at + length);
				at += length;
			} else if (letter == 'l') {
				if (at + 1 > bytes.length) return null;
				int count = bytes[at++] & 0xFF;
				if (count > Lmp.MAX_LIST || at + 8 * count > bytes.length) return null;
				m.list = new long[count];
				for (int i = 0; i < count; i++) {
					m.list[i] = get(bytes, at, 8);
					at += 8;
				}
			} else {
				return null;
			}
		}
		return at == bytes.length ? m : null;
	}

	private static int put(byte[] out, int at, long v, int width) {
		for (int i = width - 1; i >= 0; i--) out[at++] = (byte) (v >>> (8 * i));
		return at;
	}

	private static long get(byte[] in, int at, int width) {
		long v = 0;
		for (int i = 0; i < width; i++) v = (v << 8) | (in[at + i] & 0xFF);
		return v;
	}
}
