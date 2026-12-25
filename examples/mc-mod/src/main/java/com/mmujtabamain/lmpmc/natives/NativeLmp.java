package com.mmujtabamain.lmpmc.natives;

/**
 * Raw JNI declarations matching {@code protocol/ffi/lmp_abi.h} (ABI version 3) and the symbol prefix in
 * {@code protocol/ffi/lmp_jni.c}.
 *
 * <p>These methods are raw bindings only. All validation, owner-thread confinement, bounded
 * queues and status handling live in {@link CoreClient}, {@link CoreServer} and {@link NativeLoader}. The native
 * library must be loaded through {@link NativeLoader} before any method here is called.</p>
 */
public final class NativeLmp
{
    public static final int ABI_VERSION = 3;

    public static final int OK = 0;
    public static final int INVALID_ARGUMENT = -1;
    public static final int INVALID_HANDLE = -2;
    public static final int INVALID_ENUM = -3;
    public static final int TOO_LARGE = -4;
    public static final int NOT_READY = -5;
    public static final int UNAUTHORIZED = -6;
    public static final int BACKPRESSURE = -7;
    public static final int UNSUPPORTED = -8;
    public static final int NOT_FOUND = -9;
    public static final int BUFFER_TOO_SMALL = -10;
    public static final int ABI_MISMATCH = -11;
    public static final int INTERNAL = -12;

    public static final int MOVEMENT_STREAM = 1;
    public static final int BLOCK_STREAM = 3;
    public static final int STATUS_STREAM = 4;
    public static final int MOVEMENT_ELEMENT = 40;
    public static final int BLOCK_ELEMENT = 12;
    public static final int STATUS_ELEMENT = 123;
    public static final int MAX_ELEMENT = 127;
    public static final int DIGEST_SIZE = 32;
    public static final int PACKET_CEILING = 1200;
    public static final int UPSTREAM = 0;
    public static final int MODE_RELAY = 1;
    public static final int MODE_PEERS = 2;
    public static final int MODE_MESH = 4;
    public static final int MODE_RANDOM = 8;
    public static final int ROLE_PUBLISH = 1;
    public static final int ROLE_SUBSCRIBE = 2;

    public static final int EVENT_PREVIEW = 0;
    public static final int EVENT_VERDICT = 1;
    public static final int EVENT_COVERAGE = 2;
    public static final int EVENT_DISCARD = 3;
    public static final int EVENT_GRANT = 4;
    public static final int EVENT_REVOKE = 5;

    public static final int EVENT_META_WORDS = 12;
    public static final int EV_TYPE = 0;
    public static final int EV_FLAGS = 1;
    public static final int EV_STREAM = 2;
    public static final int EV_SESSION = 3;
    public static final int EV_SEQUENCE = 4;
    public static final int EV_SUBSCRIBER = 5;
    public static final int EV_GRANT = 6;
    public static final int EV_GROUP = 7;
    public static final int EV_REASON = 8;
    public static final int EV_ELEMENT = 9;
    public static final int EV_PAYLOAD_LEN = 10;
    public static final int EV_ACCEPTED = 11;

    public static final int CLIENT_STATE_WORDS = 39;
    public static final int CS_SESSION = 0;
    public static final int CS_PLAYER = 1;
    public static final int CS_WELCOMED = 2;
    public static final int CS_MODE = 3;
    public static final int CS_PEER_PORT = 4;
    public static final int CS_SERVER_RTT = 5;
    public static final int CS_PUBLISHED = 6;
    public static final int CS_PREVIEWS_SENT = 7;
    public static final int CS_PREVIEWS_DROPPED = 8;
    public static final int CS_PEER_INVALID = 9;
    public static final int CS_UPSTREAM_INVALID = 10;
    public static final int CS_UNAUTHORIZED_PREVIEWS = 11;
    public static final int CS_BACKPRESSURE = 12;
    public static final int CS_RELAYED_RECEIVED = 13;
    public static final int CS_STALE_PREVIEWS = 14;
    public static final int CS_TRANSFERS = 15;
    public static final int CS_TRANSFER_OFF_SUM = 16;
    public static final int CS_TRANSFER_OFF_COUNT = 17;
    public static final int CS_TRANSFER_OFF_MAX = 18;
    public static final int CS_PROBE_SUCCESSES = 19;
    public static final int CS_PROBE_FAILURES = 20;
    public static final int CS_HELLOS_REJECTED = 21;
    public static final int CS_REFUSED_CONNECTIONS = 22;
    public static final int CS_COVERAGE_RECEIVED = 23;
    public static final int CS_OUTBOX_PENDING = 24;
    public static final int CS_OUTBOX_DROPPED = 25;
    public static final int CS_EVENTS_DROPPED = 26;
    public static final int CS_LINK_COUNT = 27;
    public static final int CS_GRANT_COUNT = 28;
    public static final int CS_RECENT_LEAD = 29;
    public static final int CS_SERVER_WAIT = 30;
    public static final int CS_PROCESSING_DELAY = 31;
    public static final int CS_LEAD_SUM = 32;
    public static final int CS_LEAD_COUNT = 33;
    public static final int CS_PREVIEWS_RECEIVED = 34;
    public static final int CS_PREVIEWS_LATE = 35;
    public static final int CS_PREVIEWS_INVALID = 36;
    public static final int CS_VERDICTS_ACCEPTED = 37;
    public static final int CS_VERDICTS_REJECTED = 38;

    public static final int SERVER_STATE_WORDS = 8;
    public static final int SS_SERVER_WAIT = 0;
    public static final int SS_PROCESSING_DELAY = 1;
    public static final int SS_RELAY_ENABLED = 2;
    public static final int SS_PAUSED = 3;
    public static final int SS_OUTBOX_PENDING = 4;
    public static final int SS_OUTBOX_DROPPED = 5;
    public static final int SS_SESSION_COUNT = 6;
    public static final int SS_GRANT_COUNT = 7;

    public static final int SERVER_METRIC_WORDS = 14;
    public static final int SM_SUBMISSIONS = 0;
    public static final int SM_VERDICTS = 1;
    public static final int SM_ACCEPTED = 2;
    public static final int SM_REJECTED = 3;
    public static final int SM_MISMATCHES = 4;
    public static final int SM_DUPLICATES = 5;
    public static final int SM_INVALID = 6;
    public static final int SM_RELAYED = 7;
    public static final int SM_GRANTS = 8;
    public static final int SM_REVOCATIONS = 9;
    public static final int SM_TRANSFERS = 10;
    public static final int SM_INTRODUCTIONS = 11;
    public static final int SM_DECLINED = 12;
    public static final int SM_COVERAGE = 13;

    public static final int SESSION_WORDS = 12;
    public static final int SES_CONN = 0;
    public static final int SES_PLAYER = 1;
    public static final int SES_ID = 2;
    public static final int SES_MODE = 3;
    public static final int SES_PEER_PORT = 4;
    public static final int SES_HELLO = 5;
    public static final int SES_PEERS = 6;
    public static final int SES_RTT = 7;
    public static final int SES_OUTGOING_CAP = 8;
    public static final int SES_INCOMING_CAP = 9;
    public static final int SES_PHYSICAL_CAP = 10;
    public static final int SES_PRESENT = 11;

    public static final int GRANT_WORDS = 7;
    public static final int GR_ID = 0;
    public static final int GR_PUBLISHER_CONN = 1;
    public static final int GR_SUBSCRIBER_CONN = 2;
    public static final int GR_GROUP = 3;
    public static final int GR_LEASE_UNTIL = 4;
    public static final int GR_PUBLISHER_SESSION = 5;
    public static final int GR_SUBSCRIBER_SESSION = 6;

    public static final int MEMBER_WORDS = 5;
    public static final int ME_SESSION = 0;
    public static final int ME_CONN = 1;
    public static final int ME_GROUP = 2;
    public static final int ME_ROLE = 3;
    public static final int ME_GENERATION = 4;

    public static final int GROUP_WORDS = 3;
    public static final int GRP_ID = 0;
    public static final int GRP_PUBLISHERS = 1;
    public static final int GRP_SUBSCRIBERS = 2;

    public static final int MEASUREMENT_WORDS = 6;
    public static final int MS_PAIR = 0;
    public static final int MS_A_CONN = 1;
    public static final int MS_B_CONN = 2;
    public static final int MS_RTT = 3;
    public static final int MS_OK = 4;
    public static final int MS_EXPIRES = 5;

    public static final int PUBLISHER_WORDS = 4;
    public static final int PUB_SESSION = 0;
    public static final int PUB_COVERAGE = 1;
    public static final int PUB_NEWEST = 2;
    public static final int PUB_LAST_RELAYED = 3;

    public static final int CLIENT_GRANT_WORDS = 6;
    public static final int CG_ID = 0;
    public static final int CG_PUBLISHER = 1;
    public static final int CG_SUBSCRIBER = 2;
    public static final int CG_GROUP = 3;
    public static final int CG_LEASE_UNTIL = 4;
    public static final int CG_LAST_PREVIEW = 5;

    public static final int CLIENT_LINK_WORDS = 7;
    public static final int CL_CONN = 0;
    public static final int CL_SESSION = 1;
    public static final int CL_PAIR = 2;
    public static final int CL_READY = 3;
    public static final int CL_OUTBOUND = 4;
    public static final int CL_RTT = 5;
    public static final int CL_LAST_USED = 6;

    public static final int STREAM_WORDS = 5;
    public static final int ST_STREAM = 0;
    public static final int ST_ELEMENT = 1;
    public static final int ST_PAYLOAD_BOUND = 2;
    public static final int ST_PUBLISHERS = 3;
    public static final int ST_GROUPS = 4;

    public static final int SUBMISSION_META_WORDS = 5;
    public static final int SUB_CONN = 0;
    public static final int SUB_SESSION = 1;
    public static final int SUB_PLAYER = 2;
    public static final int SUB_STREAM = 3;
    public static final int SUB_SEQUENCE = 4;

    private NativeLmp() { }

    /** Fixed element size advertised by the core for the element streams registered by the FFI. */
    public static int elementBytes(long stream)
    {
        if (stream == MOVEMENT_STREAM) return MOVEMENT_ELEMENT;
        if (stream == BLOCK_STREAM) return BLOCK_ELEMENT;
        if (stream == STATUS_STREAM) return STATUS_ELEMENT;
        return -1;
    }

    static native int abiVersion();

    static native long createClient(long[] config, int mode, int peerPort);

    static native long createServer(long[] config, long run);

    static native void destroyClient(long handle);

    static native void destroyServer(long handle);

    static native int clientStart(long handle);

    static native int clientSetMode(long handle, int mode, int peerPort, long now);

    static native int clientSetRtt(long handle, long rtt, long now);

    static native int clientService(long handle, long now);

    static native int clientReceive(long handle, int conn, int channel, byte[] bytes, int length,
                                    long now);

    static native int clientPeerOpened(long handle, int link, long pair, int ipv4, int port,
                                       long now);

    static native int clientPeerClosed(long handle, int link, long now);

    static native int clientNextDial(long handle, long[] out);

    static native int clientNextHangup(long handle);

    static native int clientPollOut(long handle, int[] meta, byte[] buffer);

    static native int clientPollEvent(long handle, long[] meta, byte[] payload);

    static native int clientState(long handle, long[] out);

    static native long clientRecentLead(long handle, long now);

    static native int clientPublish(long handle, long stream, byte[] element, int length, long now,
                                    long[] outSequence);

    static native int clientPreview(long handle, long stream, long group, long sequence,
                                    byte[] element, int length, long now, int[] outSent);

    static native int clientPlayerOf(long handle, long session);

    static native long clientSessionOf(long handle, int player);

    static native int clientPublisherCount(long handle, long stream);

    static native int clientPublisherInfo(long handle, long stream, int index, long[] out);

    static native int clientPublisherInfoBySession(long handle, long stream, long session,
                                                   long[] out);

    static native int clientStreams(long handle, long[] out);

    static native int clientGrants(long handle, long[] out);

    static native int clientLinks(long handle, long[] out);

    static native long serverConnect(long handle, int conn, int player, int ipv4, int port);

    static native int serverDisconnect(long handle, int conn, long now);

    static native int serverReceive(long handle, int conn, int channel, byte[] bytes, int length,
                                    long now);

    static native int serverInterest(long handle, int publisherConn, int subscriberConn,
                                     boolean on, long now);

    static native int serverIntroduce(long handle, int publisherConn, int subscriberConn,
                                      long group, long now, long[] outPair);

    static native int serverGrant(long handle, int publisherConn, int subscriberConn, long group,
                                  long now, long[] outGrant);

    static native int serverRevoke(long handle, long grant, int reason);

    static native int serverRenewGrant(long handle, int conn, long grant, long now);

    static native int serverMovePublication(long handle, int conn, long stream, long fromGroup,
                                            long toGroup, long now, long[] outGeneration);

    static native int serverCoverage(long handle, int conn, long stream, long sequence);

    static native int serverRelay(long handle, int conn, long stream, long sequence,
                                  byte[] element, int length);

    static native int serverPollSubmission(long handle, long[] meta, byte[] payload);

    static native int serverVerdict(long handle, int conn, long stream, long sequence,
                                    boolean accepted, byte[] digest, int digestLength);

    static native int serverSetTiming(long handle, long serverWait, long processingDelay);

    static native int serverAdvertiseTiming(long handle);

    static native int serverSetRelay(long handle, boolean on);

    static native int serverSetPaused(long handle, boolean on);

    static native int serverService(long handle, long now);

    static native int serverPollOut(long handle, int[] meta, byte[] buffer);

    static native int serverState(long handle, long[] out);

    static native int serverMetrics(long handle, long[] out);

    static native int serverSessions(long handle, long[] out);

    static native int serverSession(long handle, int conn, long[] out);

    static native int serverGrants(long handle, long[] out);

    static native int serverMembers(long handle, long[] out);

    static native int serverGroups(long handle, long[] out);

    static native int serverMeasurements(long handle, long[] out);
}
