package com.mmujtabamain.lmpnetplay.lmp;

/**
 * Every LMP record type, its wire code (the enum ordinal), its schema and its channel, exactly as
 * in the spec (docs/spec/lmp.md section 4). Schema letters: b u8, h u16, w u32, q u64,
 * p payload (u16 length + bytes), l list (u8 count + count u64).
 */
public enum MsgType {
	NONE("", -1),
	HELLO("bhw", Lmp.CHANNEL_CONTROL),
	WELCOME("qwwh", Lmp.CHANNEL_CONTROL),
	SUBSCRIBE("qbq", Lmp.CHANNEL_CONTROL),
	SUBSCRIPTION("qbqb", Lmp.CHANNEL_CONTROL),
	UNSUBSCRIBE("qb", Lmp.CHANNEL_CONTROL),
	STREAM("qbhl", Lmp.CHANNEL_CONTROL),
	BASELINE_BEGIN("qqqw", Lmp.CHANNEL_CONTROL),
	BASELINE_CHUNK("qhp", Lmp.CHANNEL_CONTROL),
	BASELINE_END("qqh", Lmp.CHANNEL_CONTROL),
	COVERAGE("qqq", Lmp.CHANNEL_CONTROL),
	RECOVERY("qqqb", Lmp.CHANNEL_CONTROL),
	DISCOVER("qbl", Lmp.CHANNEL_CONTROL),
	CANDIDATES("ql", Lmp.CHANNEL_CONTROL),
	PROBE_ASK("qq", Lmp.CHANNEL_CONTROL),
	INTRODUCTION("qqwhwb", Lmp.CHANNEL_CONTROL),
	PROBE_DONE("qqwb", Lmp.CHANNEL_CONTROL),
	ADMIT_ASK("qqqwq", Lmp.CHANNEL_CONTROL),
	ADMIT_OFFER("qqqw", Lmp.CHANNEL_CONTROL),
	ADMIT_REPLY("qb", Lmp.CHANNEL_CONTROL),
	GRANT("qqqqqqw", Lmp.CHANNEL_CONTROL),
	GRANT_TRANSFER("qqqq", Lmp.CHANNEL_CONTROL),
	REVOKE("qb", Lmp.CHANNEL_CONTROL),
	RENEW("l", Lmp.CHANNEL_CONTROL),
	RELEASE("qb", Lmp.CHANNEL_CONTROL),
	SERVER_TIMING("qww", Lmp.CHANNEL_CONTROL),
	RTT_REPORT("w", Lmp.CHANNEL_CONTROL),
	PEER_TIMING("qw", Lmp.CHANNEL_CONTROL),
	PEER_HELLO("qqqb", Lmp.CHANNEL_CONTROL),
	SUBMIT("qqqp", Lmp.CHANNEL_EVENTS),
	CANONICAL("qbqqqp", Lmp.CHANNEL_EVENTS),
	REJECT("qqqh", Lmp.CHANNEL_EVENTS),
	RESYNC("qq", Lmp.CHANNEL_EVENTS),
	PREVIEW("qqqqp", Lmp.CHANNEL_PREVIEW),
	RELAY("qqqp", Lmp.CHANNEL_PREVIEW),
	PROBE("qqq", Lmp.CHANNEL_PREVIEW),
	PROBE_REPLY("qqq", Lmp.CHANNEL_PREVIEW),
	REPORT("qqww", Lmp.CHANNEL_CONTROL),
	PLAYER("qwb", Lmp.CHANNEL_CONTROL);

	public final String schema;
	public final int channel;

	MsgType(String schema, int channel) {
		this.schema = schema;
		this.channel = channel;
	}

	private static final MsgType[] BY_CODE = values();

	public int code() {
		return ordinal();
	}

	/** The type for a wire code, or null for zero and unknown codes. */
	public static MsgType of(int code) {
		return code > 0 && code < BY_CODE.length ? BY_CODE[code] : null;
	}

	/** Number of scalar fields (letters other than p and l). */
	public int scalarCount() {
		int n = 0;
		for (char c : schema.toCharArray()) if (c != 'p' && c != 'l') n++;
		return n;
	}
}
