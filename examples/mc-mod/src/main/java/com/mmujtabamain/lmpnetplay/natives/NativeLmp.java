package com.mmujtabamain.lmpnetplay.natives;

import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * The native core library loader and the flat JNI declarations of the C ABI. Protocol logic lives
 * in the C3 core; this class only maps platform names, extracts the bundled library once and
 * declares the primitive calls.
 */
public final class NativeLmp {
	private NativeLmp() {}

	public static final int ABI_VERSION = 1;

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
	public static final int OPERATION_STREAM = 2;
	public static final int MAX_OPERATION = 64;
	public static final int MAX_ELEMENT = 127;
	public static final int PACKET_CEILING = 1200;
	public static final int UPSTREAM = 0;

	public static final int MODE_RELAY = 1;
	public static final int MODE_PEERS = 2;
	public static final int MODE_MESH = 4;
	public static final int MODE_RANDOM = 8;
	public static final int MODE_OPERATIONS = 16;

	public static final int EVENT_PREVIEW = 0;
	public static final int EVENT_DELIVER = 1;
	public static final int EVENT_REJECT = 2;
	public static final int EVENT_EXPIRE = 3;
	public static final int EVENT_DISCARD = 4;
	public static final int EVENT_CHECKPOINT = 5;
	public static final int EVENT_BASELINE = 6;
	public static final int EVENT_GAP = 7;

	public static final int EVENT_META_WORDS = 11;
	public static final int EV_TYPE = 0;
	public static final int EV_FLAGS = 1;
	public static final int EV_STREAM = 2;
	public static final int EV_SESSION = 3;
	public static final int EV_SEQUENCE = 4;
	public static final int EV_REVISION = 5;
	public static final int EV_OUTCOME = 6;
	public static final int EV_MATCHED = 7;
	public static final int EV_CHANGED = 8;
	public static final int EV_LEAD = 9;
	public static final int EV_PAYLOAD_LEN = 10;

	public static final int CLIENT_STATE_WORDS = 50;
	public static final int CS_SESSION = 0;
	public static final int CS_PLAYER = 1;
	public static final int CS_WELCOMED = 2;
	public static final int CS_MODE = 3;
	public static final int CS_PEER_PORT = 4;
	public static final int CS_SERVER_RTT = 5;
	public static final int CS_OPERATIONS_OFFERED = 6;
	public static final int CS_OPERATIONS_PENDING = 7;
	public static final int CS_PUBLISHED = 8;
	public static final int CS_PREVIEWS_SENT = 9;
	public static final int CS_PREVIEWS_DROPPED = 10;
	public static final int CS_PEER_INVALID = 11;
	public static final int CS_UPSTREAM_INVALID = 12;
	public static final int CS_UNAUTHORIZED_PREVIEWS = 13;
	public static final int CS_BACKPRESSURE = 14;
	public static final int CS_RELAYED_RECEIVED = 15;
	public static final int CS_RESYNCS = 16;
	public static final int CS_STALE_PREVIEWS = 17;
	public static final int CS_TRANSFERS = 18;
	public static final int CS_TRANSFER_OFF_SUM = 19;
	public static final int CS_TRANSFER_OFF_COUNT = 20;
	public static final int CS_TRANSFER_OFF_MAX = 21;
	public static final int CS_PROBE_SUCCESSES = 22;
	public static final int CS_PROBE_FAILURES = 23;
	public static final int CS_HELLOS_REJECTED = 24;
	public static final int CS_REFUSED_CONNECTIONS = 25;
	public static final int CS_COVERAGE_RECEIVED = 26;
	public static final int CS_OPS_SHOWN = 27;
	public static final int CS_OPS_DUPLICATES = 28;
	public static final int CS_OPS_LATE = 29;
	public static final int CS_OPS_DROPPED = 30;
	public static final int CS_OPS_ACCEPTED = 31;
	public static final int CS_OPS_REJECTED = 32;
	public static final int CS_OPS_EXPIRED = 33;
	public static final int CS_OPS_COMPLETED = 34;
	public static final int CS_OUTBOX_PENDING = 35;
	public static final int CS_OUTBOX_DROPPED = 36;
	public static final int CS_EVENTS_DROPPED = 37;
	public static final int CS_LINK_COUNT = 38;
	public static final int CS_GRANT_COUNT = 39;
	public static final int CS_SERVER_WAIT = 40;
	public static final int CS_PROCESSING_DELAY = 41;
	public static final int CS_RECENT_LEAD = 42;
	public static final int CS_OPERATION_SEQUENCE = 43;
	public static final int CS_LEAD_SUM = 44;
	public static final int CS_LEAD_COUNT = 45;
	public static final int CS_PREVIEWS_RECEIVED = 46;
	public static final int CS_COVERED_DUPLICATES = 47;
	public static final int CS_COVERED_LATE = 48;
	public static final int CS_COVERED_EXPIRED = 49;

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
	public static final int SM_ACCEPTED = 1;
	public static final int SM_TRANSFORMED = 2;
	public static final int SM_REJECTED = 3;
	public static final int SM_REPEATS = 4;
	public static final int SM_RESYNCS = 5;
	public static final int SM_INVALID = 6;
	public static final int SM_RELAYED = 7;
	public static final int SM_GRANTS = 8;
	public static final int SM_REVOCATIONS = 9;
	public static final int SM_TRANSFERS = 10;
	public static final int SM_INTRODUCTIONS = 11;
	public static final int SM_DECLINED = 12;
	public static final int SM_COVERAGE = 13;

	public static final int SESSION_WORDS = 14;
	public static final int SES_CONN = 0;
	public static final int SES_PLAYER = 1;
	public static final int SES_ID = 2;
	public static final int SES_MODE = 3;
	public static final int SES_PEER_PORT = 4;
	public static final int SES_HELLO = 5;
	public static final int SES_OPERATIONS = 6;
	public static final int SES_PEERS = 7;
	public static final int SES_RTT = 8;
	public static final int SES_OUTGOING_CAP = 9;
	public static final int SES_INCOMING_CAP = 10;
	public static final int SES_PHYSICAL_CAP = 11;
	public static final int SES_OPERATIONS_OFFERED = 12;
	public static final int SES_PRESENT = 13;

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
	public static final int CL_CLIENT = 0;
	public static final int CL_SESSION = 1;
	public static final int CL_PAIR = 2;
	public static final int CL_READY = 3;
	public static final int CL_OUTBOUND = 4;
	public static final int CL_RTT = 5;
	public static final int CL_LAST_USED = 6;

	private static boolean loaded;

	private static String platform() {
		String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
		if (os.contains("mac") && (arch.equals("aarch64") || arch.equals("arm64"))) return "macos-aarch64";
		if (os.contains("linux") && (arch.equals("amd64") || arch.equals("x86_64") || arch.equals("x64"))) return "linux-x86_64";
		if (os.contains("win") && (arch.equals("amd64") || arch.equals("x86_64") || arch.equals("x64"))) return "windows-x86_64";
		throw new UnsupportedOperationException("Unsupported LMP native platform: " + System.getProperty("os.name") + "/" + System.getProperty("os.arch"));
	}

	private static String libraryName(String platform) {
		return switch (platform) {
			case "macos-aarch64" -> "liblmpjni.dylib";
			case "linux-x86_64" -> "liblmpjni.so";
			case "windows-x86_64" -> "lmpjni.dll";
			default -> throw new UnsupportedOperationException("Unsupported LMP native platform: " + platform);
		};
	}

	/** Loads the native library once and verifies the ABI version. */
	public static synchronized void load() {
		if (loaded) return;
		try {
			String override = System.getProperty("lmp.native.path");
			String path;
			if (override != null && !override.isBlank()) {
				Path file = Paths.get(override).toAbsolutePath().normalize();
				if (!Files.isRegularFile(file)) throw new IllegalStateException("LMP native library not found: " + file);
				path = file.toString();
			} else {
				String platform = platform();
				String library = libraryName(platform);
				String resource = "/native/" + platform + "/" + library;
				try (InputStream in = NativeLmp.class.getResourceAsStream(resource)) {
					if (in == null) throw new IllegalStateException("LMP native library missing from jar: " + resource + " (platform " + platform + ")");
					Path dir = Files.createTempDirectory("lmp-netplay-native-");
					Path file = dir.resolve(library);
					Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
					file.toFile().deleteOnExit();
					dir.toFile().deleteOnExit();
					path = file.toAbsolutePath().toString();
				}
			}
			System.load(path);
			int version = abiVersion();
			if (version != ABI_VERSION) {
				throw new IllegalStateException("LMP native ABI mismatch: library " + version + ", expected " + ABI_VERSION);
			}
			loaded = true;
		} catch (UnsupportedOperationException | IllegalStateException e) {
			throw e;
		} catch (Throwable t) {
			throw new IllegalStateException("Could not load the LMP native library: " + t.getMessage(), t);
		}
	}

	public static boolean loaded() {
		return loaded;
	}

	public static long[] config(LmpConfig c) {
		return new long[] {
			c.outgoingCap, c.incomingCap, c.physicalCap, c.probeBudget,
			c.enterSaving, c.probeTimeout, c.probeSpacing, c.staleMeasurement,
			c.lease, c.leaseRenew, c.idleDemote, c.expiry, c.operationExpiry
		};
	}

	static native int abiVersion();

	public static native long createClient(long[] config, int mode, int peerPort);
	public static native long createServer(long[] config, long run);
	public static native void destroyClient(long handle);
	public static native void destroyServer(long handle);

	public static native int clientStart(long handle);
	public static native int clientSetMode(long handle, int mode, int peerPort, long now);
	public static native int clientSetRtt(long handle, long rtt, long now);
	public static native int clientService(long handle, long now);
	public static native int clientReceive(long handle, int conn, int channel, byte[] bytes, int length, long now);
	public static native int clientPeerOpened(long handle, int link, long pair, int ipv4, int port, long now);
	public static native int clientPeerClosed(long handle, int link, long now);
	public static native int clientNextDial(long handle, long[] out);
	public static native int clientNextHangup(long handle);
	public static native int clientPollOut(long handle, int[] meta, byte[] buffer);
	public static native int clientPollEvent(long handle, long[] meta, byte[] payload);
	public static native int clientState(long handle, long[] out);
	public static native long clientRecentLead(long handle, long now);
	public static native int clientSubmitOperation(long handle, byte[] payload, int length, long now, long[] outSequence);
	public static native int clientPublishCovered(long handle, long stream, long newest, byte[] element, int length, long now, int[] outSent);
	public static native int clientPreviewCovered(long handle, long stream, long group, long newest, int element, byte[] payload, int length, int[] outSent);
	public static native int clientCoveredCheckpoint(long handle, long stream, long publisher, long coverage, long now);
	public static native int clientPlayerOf(long handle, long session);
	public static native long clientSessionOf(long handle, int player);
	public static native int clientPublisherCount(long handle);
	public static native int clientPublisherInfo(long handle, int index, long[] out);
	public static native int clientPublisherInfoBySession(long handle, long session, long[] out);
	public static native int clientPublisherLatest(long handle, long session, long now, byte[] buffer, long[] outSequence, int[] outLength);
	public static native int clientPublisherElement(long handle, long session, long sequence, byte[] buffer, int[] outLength);
	public static native int clientGrants(long handle, long[] out);
	public static native int clientLinks(long handle, long[] out);

	public static native long serverConnect(long handle, int conn, int player, int ipv4, int port);
	public static native int serverDisconnect(long handle, int conn, long now);
	public static native int serverReceive(long handle, int conn, int channel, byte[] bytes, int length, long now);
	public static native int serverInterest(long handle, int publisherConn, int subscriberConn, boolean on, long now);
	public static native int serverIntroduce(long handle, int publisherConn, int subscriberConn, long group, long now, long[] outPair);
	public static native int serverGrant(long handle, int publisherConn, int subscriberConn, long group, long now, long[] outGrant);
	public static native int serverRevoke(long handle, long grant, int reason);
	public static native int serverRenewGrant(long handle, int conn, long grant, long now);
	public static native int serverMovePublication(long handle, int conn, long stream, long fromGroup, long toGroup, long now, long[] outGeneration);
	public static native int serverOpen(long handle, int conn, int kind, long[] outOperation);
	public static native int serverDecide(long handle, int conn, long operation, boolean accept);
	public static native int serverComplete(long handle, int conn, long operation);
	public static native int serverCoverage(long handle, int conn, long sequence);
	public static native int serverRelay(long handle, int conn, long sequence, byte[] element, int length);
	public static native int serverSetTiming(long handle, long serverWait, long processingDelay);
	public static native int serverAdvertiseTiming(long handle);
	public static native int serverSetRelay(long handle, boolean on);
	public static native int serverSetPaused(long handle, boolean on);
	public static native int serverService(long handle, long now);
	public static native int serverPollOut(long handle, int[] meta, byte[] buffer);
	public static native int serverState(long handle, long[] out);
	public static native int serverMetrics(long handle, long[] out);
	public static native int serverSessions(long handle, long[] out);
	public static native int serverSession(long handle, int conn, long[] out);
	public static native int serverGrants(long handle, long[] out);
	public static native int serverMembers(long handle, long[] out);
	public static native int serverGroups(long handle, long[] out);
	public static native int serverMeasurements(long handle, long[] out);
}
