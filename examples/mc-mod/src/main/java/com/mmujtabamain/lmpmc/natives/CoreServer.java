package com.mmujtabamain.lmpmc.natives;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Thin owner-thread wrapper over the LMP ABI v3 server core.
 *
 * <p>Only the direct-preview matchmaking/coordination calls are exposed: session connect and
 * disconnect, upstream record intake, interest, introductions, grants, submission polling, verdicts,
 * stream coverage, explicit relay and service. Server relay and decided operations are otherwise not
 * wired by the mod.</p>
 */
public final class CoreServer implements AutoCloseable
{
    public static final int MAX_OUTBOUND_QUEUE = 8192;

    private final Thread ownerThread;
    private final ArrayDeque<Outbound> outbound = new ArrayDeque<>();
    private long handle;
    private boolean closed;
    private long droppedOutbound;
    private long drainErrors;
    private long lastErrorStatus;
    private final int[] outMeta = new int[2];
    private final byte[] outBuffer = new byte[NativeLmp.PACKET_CEILING];
    private final long[] submissionMeta = new long[NativeLmp.SUBMISSION_META_WORDS];
    private final byte[] submissionBuffer = new byte[NativeLmp.MAX_ELEMENT];

    public CoreServer(LmpConfig config, long run)
    {
        if (config == null) throw new IllegalArgumentException("config");
        if (!NativeLoader.isAvailable())
        {
            throw new IllegalStateException("LMP native library unavailable: "
                                            + NativeLoader.failureReason());
        }
        this.ownerThread = Thread.currentThread();
        this.handle = NativeLmp.createServer(config.toNative(), run);
        if (this.handle == 0) throw new NativeLmpException("createServer", NativeLmp.INTERNAL);
    }

    public Thread ownerThread()
    {
        return ownerThread;
    }

    public boolean isClosed()
    {
        return closed;
    }

    private void requireOwner()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP server core must be called on its owner thread");
        if (closed || handle == 0) throw new IllegalStateException("LMP server core is closed");
    }

    public long connect(int conn, int player, int ipv4, int port)
    {
        requireOwner();
        long session = NativeLmp.serverConnect(handle, conn, player, ipv4, port);
        afterMutation();
        if (session == 0) throw new NativeLmpException("serverConnect", NativeLmp.NOT_READY);
        return session;
    }

    public void disconnect(int conn, long now)
    {
        requireOwner();
        int status = NativeLmp.serverDisconnect(handle, conn, now);
        afterMutation();
        NativeLmpException.check(status, "serverDisconnect");
    }

    public void receive(int conn, int channel, byte[] record, long now)
    {
        requireOwner();
        if (record == null) throw new IllegalArgumentException("record");
        int status = NativeLmp.serverReceive(handle, conn, channel, record, record.length, now);
        afterMutation();
        NativeLmpException.check(status, "serverReceive");
    }

    public void interest(int publisherConn, int subscriberConn, boolean on, long now)
    {
        requireOwner();
        int status = NativeLmp.serverInterest(handle, publisherConn, subscriberConn, on, now);
        afterMutation();
        NativeLmpException.check(status, "serverInterest");
    }

    public long introduce(int publisherConn, int subscriberConn, long group, long now)
    {
        requireOwner();
        long[] out = new long[1];
        int status = NativeLmp.serverIntroduce(
                handle, publisherConn, subscriberConn, group, now,
                out
        );
        afterMutation();
        NativeLmpException.check(status, "serverIntroduce");
        return out[0];
    }

    public long grant(int publisherConn, int subscriberConn, long group, long now)
    {
        requireOwner();
        long[] out = new long[1];
        int status = NativeLmp.serverGrant(handle, publisherConn, subscriberConn, group, now, out);
        afterMutation();
        NativeLmpException.check(status, "serverGrant");
        return out[0];
    }

    public void revoke(long grant, int reason)
    {
        requireOwner();
        int status = NativeLmp.serverRevoke(handle, grant, reason);
        afterMutation();
        NativeLmpException.check(status, "serverRevoke");
    }

    public void renewGrant(int conn, long grant, long now)
    {
        requireOwner();
        int status = NativeLmp.serverRenewGrant(handle, conn, grant, now);
        afterMutation();
        NativeLmpException.check(status, "serverRenewGrant");
    }

    public long movePublication(int conn, long stream, long fromGroup, long toGroup, long now)
    {
        requireOwner();
        long[] generation = new long[1];
        int status = NativeLmp.serverMovePublication(
                handle, conn, stream, fromGroup, toGroup, now,
                generation
        );
        afterMutation();
        NativeLmpException.check(status, "serverMovePublication");
        return generation[0];
    }

    public void coverage(int conn, long stream, long sequence)
    {
        requireOwner();
        int status = NativeLmp.serverCoverage(handle, conn, stream, sequence);
        afterMutation();
        NativeLmpException.check(status, "serverCoverage");
    }

    public void relay(int conn, long stream, long sequence, byte[] element)
    {
        requireOwner();
        if (element == null) throw new IllegalArgumentException("element");
        int status = NativeLmp.serverRelay(handle, conn, stream, sequence, element, element.length);
        afterMutation();
        NativeLmpException.check(status, "serverRelay");
    }

    /** Polls the next validated upstream SUBMIT; returns null when none is queued. */
    public Submission pollSubmission()
    {
        requireOwner();
        int status = NativeLmp.serverPollSubmission(handle, submissionMeta, submissionBuffer);
        if (status == 0) return null;
        if (status < 0) throw new NativeLmpException("serverPollSubmission", status);
        long stream = submissionMeta[NativeLmp.SUB_STREAM];
        int length = NativeLmp.elementBytes(stream);
        if (length < 0 || length > submissionBuffer.length) length = 0;
        return new Submission(
                (int) submissionMeta[NativeLmp.SUB_CONN],
                submissionMeta[NativeLmp.SUB_SESSION],
                (int) submissionMeta[NativeLmp.SUB_PLAYER],
                stream,
                submissionMeta[NativeLmp.SUB_SEQUENCE],
                Arrays.copyOf(submissionBuffer, length)
        );
    }

    public void verdict(int conn, long stream, long sequence, boolean accepted, byte[] digest)
    {
        requireOwner();
        byte[] bytes = digest == null ? new byte[0] : digest.clone();
        int status = NativeLmp.serverVerdict(
                handle, conn, stream, sequence, accepted, bytes,
                bytes.length
        );
        afterMutation();
        NativeLmpException.check(status, "serverVerdict");
    }

    public void service(long now)
    {
        requireOwner();
        int status = NativeLmp.serverService(handle, now);
        afterMutation();
        NativeLmpException.check(status, "serverService");
    }

    /** Sets server wait and processing delay (both in microseconds). */
    public void setTiming(long serverWaitMicros, long processingDelayMicros)
    {
        requireOwner();
        int status = NativeLmp.serverSetTiming(handle, serverWaitMicros, processingDelayMicros);
        afterMutation();
        NativeLmpException.check(status, "serverSetTiming");
    }

    /** Advertises the currently configured timing to every connected session. */
    public void advertiseTiming()
    {
        requireOwner();
        int status = NativeLmp.serverAdvertiseTiming(handle);
        afterMutation();
        NativeLmpException.check(status, "serverAdvertiseTiming");
    }

    public void setRelay(boolean on)
    {
        requireOwner();
        int status = NativeLmp.serverSetRelay(handle, on);
        afterMutation();
        NativeLmpException.check(status, "serverSetRelay");
    }

    public void setPaused(boolean on)
    {
        requireOwner();
        int status = NativeLmp.serverSetPaused(handle, on);
        afterMutation();
        NativeLmpException.check(status, "serverSetPaused");
    }

    public long[] state()
    {
        requireOwner();
        long[] out = new long[NativeLmp.SERVER_STATE_WORDS];
        int status = NativeLmp.serverState(handle, out);
        NativeLmpException.check(status, "serverState");
        return out;
    }

    public long[] metrics()
    {
        requireOwner();
        long[] out = new long[NativeLmp.SERVER_METRIC_WORDS];
        int status = NativeLmp.serverMetrics(handle, out);
        NativeLmpException.check(status, "serverMetrics");
        return out;
    }

    public List<SessionRow> sessions()
    {
        requireOwner();
        long[] out = new long[256 * NativeLmp.SESSION_WORDS];
        int rows = NativeLmp.serverSessions(handle, out);
        if (rows < 0) throw new NativeLmpException("serverSessions", rows);
        List<SessionRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
            result.add(parseSession(out, i * NativeLmp.SESSION_WORDS));
        return result;
    }

    public SessionRow session(int conn)
    {
        requireOwner();
        long[] out = new long[NativeLmp.SESSION_WORDS];
        int status = NativeLmp.serverSession(handle, conn, out);
        if (status == 0) return null;
        if (status < 0) throw new NativeLmpException("serverSession", status);
        return parseSession(out, 0);
    }

    private static SessionRow parseSession(long[] out, int o)
    {
        return new SessionRow(
                out[o + NativeLmp.SES_CONN], out[o + NativeLmp.SES_PLAYER],
                out[o + NativeLmp.SES_ID], out[o + NativeLmp.SES_MODE],
                out[o + NativeLmp.SES_PEER_PORT], out[o + NativeLmp.SES_HELLO] != 0,
                out[o + NativeLmp.SES_PEERS] != 0, out[o + NativeLmp.SES_RTT],
                out[o + NativeLmp.SES_OUTGOING_CAP], out[o + NativeLmp.SES_INCOMING_CAP],
                out[o + NativeLmp.SES_PHYSICAL_CAP], out[o + NativeLmp.SES_PRESENT]
        );
    }

    public List<GrantRow> grants()
    {
        requireOwner();
        long[] out = new long[1024 * NativeLmp.GRANT_WORDS];
        int rows = NativeLmp.serverGrants(handle, out);
        if (rows < 0) throw new NativeLmpException("serverGrants", rows);
        List<GrantRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
        {
            int o = i * NativeLmp.GRANT_WORDS;
            result.add(new GrantRow(
                    out[o], out[o + 1], out[o + 2], out[o + 3], out[o + 4],
                    out[o + 5], out[o + 6]
            ));
        }
        return result;
    }

    public List<MemberRow> members()
    {
        requireOwner();
        long[] out = new long[4096 * NativeLmp.MEMBER_WORDS];
        int rows = NativeLmp.serverMembers(handle, out);
        if (rows < 0) throw new NativeLmpException("serverMembers", rows);
        List<MemberRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
        {
            int o = i * NativeLmp.MEMBER_WORDS;
            result.add(new MemberRow(out[o], out[o + 1], out[o + 2], out[o + 3], out[o + 4]));
        }
        return result;
    }

    public List<GroupRow> groups()
    {
        requireOwner();
        long[] out = new long[4096 * NativeLmp.GROUP_WORDS];
        int rows = NativeLmp.serverGroups(handle, out);
        if (rows < 0) throw new NativeLmpException("serverGroups", rows);
        List<GroupRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
        {
            int o = i * NativeLmp.GROUP_WORDS;
            result.add(new GroupRow(out[o], out[o + 1], out[o + 2]));
        }
        return result;
    }

    public List<MeasurementRow> measurements()
    {
        requireOwner();
        long[] out = new long[256 * NativeLmp.MEASUREMENT_WORDS];
        int rows = NativeLmp.serverMeasurements(handle, out);
        if (rows < 0) throw new NativeLmpException("serverMeasurements", rows);
        List<MeasurementRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
        {
            int o = i * NativeLmp.MEASUREMENT_WORDS;
            result.add(new MeasurementRow(
                    out[o], out[o + 1], out[o + 2], out[o + 3],
                    out[o + 4] != 0, out[o + 5]
            ));
        }
        return result;
    }

    public Outbound pollOutbound()
    {
        requireOwner();
        return outbound.poll();
    }

    public int pendingOutboundCount()
    {
        return outbound.size();
    }

    public long droppedOutboundCount()
    {
        return droppedOutbound;
    }

    public long drainErrorCount()
    {
        return drainErrors;
    }

    public long lastErrorStatus()
    {
        return lastErrorStatus;
    }

    public GrantRow findGrant(int publisherConn, int subscriberConn)
    {
        for (GrantRow grant : grants())
        {
            if (grant.publisherConn() == publisherConn
                && grant.subscriberConn() == subscriberConn)
            {
                return grant;
            }
        }
        return null;
    }

    private void afterMutation()
    {
        if (!closed && handle != 0) drainNative();
    }

    private void drainNative()
    {
        for (int guard = 0; guard < 16384; guard++)
        {
            int length = NativeLmp.serverPollOut(handle, outMeta, outBuffer);
            if (length == 0) break;
            if (length < 0)
            {
                drainErrors++;
                lastErrorStatus = length;
                break;
            }
            byte[] record = Arrays.copyOf(outBuffer, length);
            if (outbound.size() >= MAX_OUTBOUND_QUEUE)
            {
                droppedOutbound++;
                continue;
            }
            outbound.add(new Outbound(outMeta[0], outMeta[1], record));
        }
    }

    @Override
    public void close()
    {
        if (closed) return;
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP server core must be destroyed on its owner thread");
        closed = true;
        long current = handle;
        handle = 0;
        if (current != 0) NativeLmp.destroyServer(current);
        outbound.clear();
    }

    public record Outbound(int conn, int channel, byte[] record)
    {
        public Outbound
        {
            record = record == null ? new byte[0] : record.clone();
        }

        @Override
        public byte[] record()
        {
            return record.clone();
        }
    }

    public record Submission(int conn, long session, int player, long stream, long sequence,
                             byte[] element)
    {
        public Submission
        {
            element = element == null ? new byte[0] : element.clone();
        }

        @Override
        public byte[] element()
        {
            return element.clone();
        }
    }

    public record SessionRow(long conn, long player, long session, long mode, long peerPort,
                             boolean hello, boolean peers, long rtt, long outgoingCap,
                             long incomingCap, long physicalCap, long present)
    {
    }

    public record GrantRow(long id, long publisherConn, long subscriberConn, long group,
                           long leaseUntil, long publisherSession, long subscriberSession)
    {
    }

    public record MemberRow(long session, long conn, long group, long role, long generation)
    {
    }

    public record GroupRow(long id, long publishers, long subscribers)
    {
    }

    public record MeasurementRow(long pair, long aConn, long bConn, long rtt, boolean ok,
                                 long expires)
    {
    }
}
