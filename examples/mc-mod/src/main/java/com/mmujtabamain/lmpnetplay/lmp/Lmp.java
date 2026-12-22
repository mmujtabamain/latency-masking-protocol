package com.mmujtabamain.lmpnetplay.lmp;

/** Constants of the Latency Masking Protocol, wire version 3 (docs/spec/lmp.md). */
public final class Lmp {
	private Lmp() {}

	public static final int VERSION = 0x4c4d5003;
	public static final int PEER_VERSION = 0x4c4d5083;

	public static final int PACKET_CEILING = 1200;
	public static final int MAX_PAYLOAD = 1024;
	public static final int MAX_LIST = 16;
	public static final int ENVELOPE = 4;

	public static final int CHANNEL_INPUT = 0;
	public static final int CHANNEL_SNAPSHOT = 1;
	public static final int CHANNEL_PREVIEW = 2;
	public static final int CHANNEL_CONTROL = 3;
	public static final int CHANNEL_EVENTS = 4;
	public static final int CHANNELS = 5;

	public static final int POLICY_AUTHORITATIVE = 0;
	public static final int POLICY_SPECULATIVE = 1;
	public static final int POLICY_LATEST_STATE = 2;
	public static final int POLICY_COVERED = 3;

	public static final int ROLE_PUBLISH = 1;
	public static final int ROLE_SUBSCRIBE = 2;

	public static final int MODE_RELAY = 1;
	public static final int MODE_PEERS = 2;
	/** Direct-preview profile (spec 9.7): routes to this subscriber need no measured saving, no caps. */
	public static final int MODE_MESH = 4;
	/** Direct-preview profile: routes need no measured saving; caps still apply. */
	public static final int MODE_RANDOM = 8;

	/** Direct-preview profile (spec 9.8): this client understands decided operations (stream 2). */
	public static final int MODE_OPERATIONS = 16;

	/** PLAYER.present: the session is here, and it understands decided operations. */
	public static final int PRESENT = 1;
	public static final int PRESENT_OPERATIONS = 2;

	/** CANONICAL outcomes. */
	public static final int OUTCOME_ACCEPTED = 0;
	public static final int OUTCOME_TRANSFORMED = 1;

	/** SUBSCRIPTION status. */
	public static final int SUB_OK = 0;
	public static final int SUB_DENIED = 1;
	public static final int SUB_REMOVED = 2;

	/** REVOKE reasons. */
	public static final int REVOKE_SESSION = 1;
	public static final int REVOKE_MEMBERSHIP = 2;
	public static final int REVOKE_RELEASED = 3;
	public static final int REVOKE_MOVED = 4;
	public static final int REVOKE_LEASE = 5;
	public static final int REVOKE_REPLACED = 6;

	/** PREVIEW / RELAY flags: bit 7 marks a COVERED batch, bits 0-6 the element size. */
	public static final int FLAG_COVERED = 0x80;

	public static final long MS = 1_000;
	public static final long SEC = 1_000_000;
}
