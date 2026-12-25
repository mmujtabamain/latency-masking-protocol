package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.natives.CoreServer;
import com.mmujtabamain.lmpmc.natives.LmpConfig;
import com.mmujtabamain.lmpmc.natives.NativeLmp;
import com.mmujtabamain.lmpmc.natives.NativeLmpException;

import java.util.*;

/**
 * Owner-thread server coordination session around the ABI v3 server core.
 *
 * <p>The server is matchmaker/authority only: it connects/disconnects players, relays upstream
 * LMP records into the core, polls validated element submissions for the consumer's outcome check and answers each with
 * a digest verdict, derives minimal tracking interest from AddEntity/RemoveEntities observations, applies adaptive
 * saving-based direct-preview admission (with explicit mesh/random mode support) and emits per-stream COVERAGE
 * after the tick's authoritative updates. It never simulates gameplay or computes previews.</p>
 */
public final class LmpServerSession implements AutoCloseable
{
    public interface OutboundSink
    {
        boolean send(int connId, int channel, byte[] record);
    }

    /**
     * Consumer-side submission check: returns whether the submitted element matches the authoritative
     * outcome. The session computes the SHA-256 digest and reports the verdict to the core.
     */
    @FunctionalInterface
    public interface SubmissionVerifier
    {
        boolean verify(int conn, long session, int player, long stream, long sequence, byte[] element);
    }

    public static final long INTRODUCE_RETRY_MICROS = 250_000L;
    public static final long SERVER_WAIT_MICROS = 50_000L;
    private static final long[] COVERED_STREAMS = {
            NativeLmp.MOVEMENT_STREAM,
            NativeLmp.BLOCK_STREAM, NativeLmp.STATUS_STREAM
    };
    private static final int MAX_STREAMS_INDEX = 5;

    private final Thread ownerThread;
    private final LmpConfig config;
    private final CoreServer core;
    private final OutboundSink outboundSink;
    private final SubmissionVerifier submissionVerifier;
    private final LinkedHashMap<Integer, LinkState> byConn = new LinkedHashMap<>();
    private final HashMap<Integer, LinkState> byEntity = new HashMap<>();
    private final LinkedHashMap<Long, Interest> interests = new LinkedHashMap<>();
    private final HashMap<Long, Long> lastIntroduceAttempt = new HashMap<>();
    private int nextConn = 1;
    private boolean closed;
    private long appliedProcessingDelayMicros;

    private long connects;
    private long disconnects;
    private long inboundRecords;
    private long submissions;
    private long verdictsAccepted;
    private long verdictsRejected;
    private long invalidRecords;
    private long interestsAdded;
    private long interestsRemoved;
    private long introductionsAttempted;
    private long introductionsCreated;
    private long grantsIssued;
    private long coveragesSent;
    private long outboundRecords;
    private long outboundDropped;
    private long tickFailures;
    private long coordinationErrors;

    private static final class LinkState
    {
        final int conn;
        final int playerEntityId;
        final String uuid;
        final long[] highWater = new long[MAX_STREAMS_INDEX];
        final long[] covered = new long[MAX_STREAMS_INDEX];

        LinkState(int conn, int playerEntityId, String uuid)
        {
            this.conn = conn;
            this.playerEntityId = playerEntityId;
            this.uuid = uuid == null ? "" : uuid;
        }
    }

    private record Interest(int publisherConn, int subscriberConn)
    {
    }

    public LmpServerSession(LmpConfig config, long run, OutboundSink outboundSink)
    {
        this(config, run, outboundSink, (conn, session, player, stream, sequence, element) -> false);
    }

    public LmpServerSession(LmpConfig config, long run, OutboundSink outboundSink,
                            SubmissionVerifier submissionVerifier)
    {
        Objects.requireNonNull(config, "config");
        this.config = config;
        this.outboundSink = outboundSink == null ? (conn, channel, record) -> false : outboundSink;
        this.submissionVerifier = submissionVerifier == null
                ? (conn, session, player, stream, sequence, element) -> false
                : submissionVerifier;
        this.ownerThread = Thread.currentThread();
        this.core = new CoreServer(config, run);
    }

    public Thread ownerThread()
    {
        return ownerThread;
    }

    public boolean isOwnerThread()
    {
        return Thread.currentThread() == ownerThread;
    }

    public boolean isClosed()
    {
        return closed;
    }

    public CoreServer core()
    {
        return core;
    }

    public long appliedProcessingDelayMicros()
    {
        return appliedProcessingDelayMicros;
    }

    /**
     * Applies server timing on the owner thread: server wait ~50ms, processing delay ms*1000us. When {@code advertise}
     * is true the updated timing is sent to all current sessions.
     */
    public void applyTiming(int processingDelayMs, boolean advertise)
    {
        requireOwner();
        int clamped = Math.max(0, Math.min(2000, processingDelayMs));
        long processing = clamped * 1_000L;
        core.setTiming(SERVER_WAIT_MICROS, processing);
        appliedProcessingDelayMicros = processing;
        if (advertise)
        {
            core.advertiseTiming();
            flushOutbound();
        }
    }

    private void requireOwner()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP server session must be used on its owner thread");
        if (closed) throw new IllegalStateException("LMP server session is closed");
    }

    /** Registers one player connection and returns the server-side conn id, or -1 on failure. */
    public int connect(int playerEntityId, String uuid, int ipv4, int port, long now)
    {
        requireOwner();
        if (byEntity.containsKey(playerEntityId)) return -1;
        int conn = allocateConn();
        if (conn <= 0) return -1;
        try
        {
            long session = core.connect(conn, playerEntityId, ipv4, port);
            if (session == 0)
            {
                invalidRecords++;
                return -1;
            }
        }
        catch (Throwable failure)
        {
            invalidRecords++;
            return -1;
        }
        LinkState link = new LinkState(conn, playerEntityId, uuid);
        byConn.put(conn, link);
        byEntity.put(playerEntityId, link);
        connects++;
        flushOutbound();
        return conn;
    }

    private int allocateConn()
    {
        if (byConn.size() >= 240) return -1;
        for (int attempt = 0; attempt < 1024; attempt++)
        {
            int candidate = nextConn++;
            if (nextConn > 1_000_000) nextConn = 1;
            if (candidate > 0 && !byConn.containsKey(candidate)) return candidate;
        }
        return -1;
    }

    public void disconnectByEntity(int playerEntityId, long now)
    {
        requireOwner();
        LinkState link = byEntity.get(playerEntityId);
        if (link != null) disconnect(link.conn, now);
    }

    public void disconnect(int conn, long now)
    {
        requireOwner();
        LinkState link = byConn.get(conn);
        if (link == null) return;
        List<Long> keys = new ArrayList<>();
        for (Map.Entry<Long, Interest> entry : interests.entrySet())
        {
            if (entry.getValue().publisherConn() == conn || entry.getValue().subscriberConn() == conn)
                keys.add(entry.getKey());
        }
        for (Long key : keys)
        {
            Interest interest = interests.remove(key);
            lastIntroduceAttempt.remove(key);
            if (interest != null) deactivateInterest(interest, now);
        }
        try
        {
            core.disconnect(conn, now);
        }
        catch (Throwable failure)
        {
            coordinationErrors++;
        }
        byConn.remove(conn);
        if (byEntity.get(link.playerEntityId) == link) byEntity.remove(link.playerEntityId);
        disconnects++;
        flushOutbound();
    }

    private void deactivateInterest(Interest interest, long now)
    {
        if (byConn.containsKey(interest.publisherConn())
            && byConn.containsKey(interest.subscriberConn()))
        {
            try
            {
                core.interest(interest.publisherConn(), interest.subscriberConn(), false, now);
            }
            catch (Throwable failure)
            {
                // The core drops interest for a disconnected slot itself; isolate stale failures.
                coordinationErrors++;
            }
        }
        interestsRemoved++;
    }

    public void receiveLmp(int conn, int channel, byte[] record, long now)
    {
        requireOwner();
        if (!byConn.containsKey(conn))
        {
            invalidRecords++;
            return;
        }
        inboundRecords++;
        try
        {
            core.receive(conn, channel, record, now);
        }
        catch (Throwable failure)
        {
            invalidRecords++;
            return;
        }
        flushOutbound();
    }

    private void processSubmissions()
    {
        for (int guard = 0; guard < 1024; guard++)
        {
            CoreServer.Submission submission;
            try
            {
                submission = core.pollSubmission();
            }
            catch (Throwable failure)
            {
                coordinationErrors++;
                return;
            }
            if (submission == null) return;
            submissions++;
            long stream = submission.stream();
            int streamId = (int) stream;
            boolean covered = streamId == stream && streamId >= 0 && streamId < MAX_STREAMS_INDEX
                              && isCoveredStream(streamId) && submission.sequence() > 0;
            if (!covered)
            {
                invalidRecords++;
                answerVerdict(submission, false, new byte[0]);
                continue;
            }
            LinkState link = byConn.get(submission.conn());
            if (link != null && submission.sequence() > link.highWater[streamId])
                link.highWater[streamId] = submission.sequence();
            boolean accepted = false;
            try
            {
                accepted = submissionVerifier.verify(
                        submission.conn(), submission.session(), submission.player(),
                        stream, submission.sequence(), submission.element()
                );
            }
            catch (Throwable failure)
            {
                coordinationErrors++;
            }
            byte[] digest = accepted
                    ? new OwnedBytes(submission.element()).digest().copy()
                    : new byte[0];
            answerVerdict(submission, accepted, digest);
        }
    }

    private void answerVerdict(CoreServer.Submission submission, boolean accepted, byte[] digest)
    {
        try
        {
            core.verdict(
                    submission.conn(), submission.stream(), submission.sequence(),
                    accepted, digest
            );
            if (accepted) verdictsAccepted++;
            else verdictsRejected++;
        }
        catch (NativeLmpException failure)
        {
            if (failure.status() != NativeLmp.NOT_READY
                && failure.status() != NativeLmp.NOT_FOUND)
            {
                coordinationErrors++;
            }
        }
        catch (Throwable failure)
        {
            coordinationErrors++;
        }
    }

    public void onAddEntity(int subscriberEntityId, int targetEntityId, long now)
    {
        requireOwner();
        LinkState subscriber = byEntity.get(subscriberEntityId);
        LinkState publisher = byEntity.get(targetEntityId);
        if (subscriber == null || publisher == null || subscriber == publisher)
            return;
        long key = pairKey(publisher.conn, subscriber.conn);
        if (interests.containsKey(key)) return;
        Interest interest = new Interest(publisher.conn, subscriber.conn);
        interests.put(key, interest);
        interestsAdded++;
        try
        {
            core.interest(publisher.conn, subscriber.conn, true, now);
            flushOutbound();
        }
        catch (Throwable failure)
        {
            coordinationErrors++;
        }
    }

    public void onRemoveEntities(int subscriberEntityId, int[] entityIds, long now)
    {
        requireOwner();
        if (entityIds == null) return;
        LinkState subscriber = byEntity.get(subscriberEntityId);
        if (subscriber == null) return;
        for (int targetEntityId : entityIds)
        {
            LinkState publisher = byEntity.get(targetEntityId);
            if (publisher == null || publisher == subscriber) continue;
            long key = pairKey(publisher.conn, subscriber.conn);
            Interest interest = interests.remove(key);
            lastIntroduceAttempt.remove(key);
            if (interest == null)
            {
                // Target may no longer be tracked; still make sure the core has no stale route.
                try
                {
                    core.interest(publisher.conn, subscriber.conn, false, now);
                }
                catch (Throwable failure)
                {
                    // Ignore: target could already be gone.
                }
                continue;
            }
            deactivateInterest(interest, now);
        }
        flushOutbound();
    }

    public void onRespawn(int subscriberEntityId, long now)
    {
        requireOwner();
        LinkState subscriber = byEntity.get(subscriberEntityId);
        if (subscriber == null) return;
        List<Long> keys = new ArrayList<>();
        for (Map.Entry<Long, Interest> entry : interests.entrySet())
        {
            if (entry.getValue().subscriberConn() == subscriber.conn) keys.add(entry.getKey());
        }
        for (Long key : keys)
        {
            Interest interest = interests.remove(key);
            lastIntroduceAttempt.remove(key);
            if (interest != null) deactivateInterest(interest, now);
        }
        flushOutbound();
    }

    /** Per-tick coordination, service, coverage and outbox flush. */
    public void tick(long now)
    {
        requireOwner();
        if (closed) return;
        try
        {
            core.service(now);
            flushOutbound();
        }
        catch (Throwable failure)
        {
            tickFailures++;
        }
        try
        {
            processSubmissions();
            flushOutbound();
        }
        catch (Throwable failure)
        {
            tickFailures++;
        }
        try
        {
            reconcileDirectPreview(now);
            flushOutbound();
        }
        catch (Throwable failure)
        {
            tickFailures++;
        }
        try
        {
            emitCoverage();
            core.service(now);
            flushOutbound();
        }
        catch (Throwable failure)
        {
            tickFailures++;
        }
    }

    private void reconcileDirectPreview(long now)
    {
        if (interests.isEmpty()) return;
        List<CoreServer.GrantRow> grants;
        Map<Integer, CoreServer.SessionRow> sessions;
        Map<Long, CoreServer.MeasurementRow> measurements;
        try
        {
            grants = core.grants();
            sessions = new HashMap<>();
            for (CoreServer.SessionRow row : core.sessions())
                sessions.put((int) row.conn(), row);
            measurements = new HashMap<>();
            for (CoreServer.MeasurementRow row : core.measurements())
                measurements.put(unorderedKey((int) row.aConn(), (int) row.bConn()), row);
        }
        catch (Throwable failure)
        {
            coordinationErrors++;
            return;
        }
        List<Interest> active = new ArrayList<>(interests.values());
        for (Interest interest : active)
        {
            LinkState publisher = byConn.get(interest.publisherConn());
            LinkState subscriber = byConn.get(interest.subscriberConn());
            if (publisher == null || subscriber == null) continue;
            CoreServer.SessionRow pubS = sessions.get(interest.publisherConn());
            CoreServer.SessionRow subS = sessions.get(interest.subscriberConn());
            if (pubS == null || subS == null || !pubS.hello() || !subS.hello()) continue;
            if (!pubS.peers() || !subS.peers() || pubS.peerPort() == 0 || subS.peerPort() == 0)
                continue;

            // Re-assert interest after both HELLOs so a tracking packet that arrived before HELLO
            // still creates the publisher-group subscription.
            try
            {
                core.interest(interest.publisherConn(), interest.subscriberConn(), true, now);
            }
            catch (Throwable failure)
            {
                coordinationErrors++;
                continue;
            }

            if (hasGrant(grants, interest)) continue;

            long pairKey = pairKey(interest.publisherConn(), interest.subscriberConn());
            CoreServer.MeasurementRow measured =
                    measurements.get(unorderedKey(interest.publisherConn(), interest.subscriberConn()));
            if (measured == null || !measured.ok())
            {
                introduceIfDue(interest, pairKey, now);
                continue;
            }

            // Subscriber's HELLO mode selects the direct-preview rule: mesh/random need no
            // saving; adaptive (peers alone) requires a measured saving of at least enterSaving.
            long subMode = subS.mode();
            boolean mesh = (subMode & NativeLmp.MODE_MESH) != 0;
            boolean random = (subMode & NativeLmp.MODE_RANDOM) != 0;
            if (random && !deterministicRandomEligible(pubS.session(), subS.session())) continue;
            if (!mesh && !random)
            {
                long saving = adaptiveSavingMicros(
                        pubS.rtt(), subS.rtt(), SERVER_WAIT_MICROS,
                        appliedProcessingDelayMicros, measured.rtt()
                );
                if (saving < config.enterSaving()) continue;
            }
            if (!mesh && !capsAllow(grants, pubS, subS)) continue;

            try
            {
                long grant = core.grant(
                        interest.publisherConn(), interest.subscriberConn(), 0L,
                        now
                );
                if (grant != 0)
                {
                    grantsIssued++;
                    grants.add(new CoreServer.GrantRow(
                            grant, interest.publisherConn(),
                            interest.subscriberConn(), 0L, 0L, 0L, 0L
                    ));
                }
            }
            catch (Throwable failure)
            {
                coordinationErrors++;
            }
        }
    }

    private void introduceIfDue(Interest interest, long pairKey, long now)
    {
        Long lastAttempt = lastIntroduceAttempt.get(pairKey);
        if (lastAttempt != null && now - lastAttempt < INTRODUCE_RETRY_MICROS) return;
        lastIntroduceAttempt.put(pairKey, now);
        introductionsAttempted++;
        try
        {
            long pair = core.introduce(
                    interest.publisherConn(), interest.subscriberConn(), 0L,
                    now
            );
            if (pair != 0) introductionsCreated++;
        }
        catch (Throwable failure)
        {
            coordinationErrors++;
        }
    }

    private static boolean hasGrant(List<CoreServer.GrantRow> grants, Interest interest)
    {
        for (CoreServer.GrantRow grant : grants)
        {
            if (grant.publisherConn() == interest.publisherConn()
                && grant.subscriberConn() == interest.subscriberConn()) return true;
        }
        return false;
    }

    private boolean capsAllow(List<CoreServer.GrantRow> grants, CoreServer.SessionRow pubS,
                              CoreServer.SessionRow subS)
    {
        int outCount = 0;
        int inCount = 0;
        for (CoreServer.GrantRow grant : grants)
        {
            if (grant.publisherConn() == pubS.conn()) outCount++;
            if (grant.subscriberConn() == subS.conn()) inCount++;
        }
        int outCap = Math.min((int) pubS.outgoingCap(), config.outgoingCap());
        int inCap = Math.min((int) subS.incomingCap(), config.incomingCap());
        return outCount < outCap && inCount < inCap;
    }

    /**
     * Expected saving of a direct peer path over the server path (spec 9.4): half of each endpoint's server RTT plus
     * server wait and processing delay, minus half the measured direct RTT, all in microseconds.
     */
    static long adaptiveSavingMicros(long publisherRtt, long subscriberRtt, long serverWait,
                                     long processingDelay, long directRtt)
    {
        return publisherRtt / 2 + serverWait + processingDelay + subscriberRtt / 2
               - directRtt / 2;
    }

    private static long unorderedKey(int aConn, int bConn)
    {
        return aConn <= bConn ? pairKey(aConn, bConn) : pairKey(bConn, aConn);
    }

    /** Deterministic random-mode rule: stable on an unordered pair of session ids. */
    private static boolean deterministicRandomEligible(long publisherSession, long subscriberSession)
    {
        long mixed = publisherSession ^ subscriberSession;
        return (mixed & 1L) == 0L;
    }

    private void emitCoverage()
    {
        for (LinkState link : byConn.values())
        {
            for (long streamLong : COVERED_STREAMS)
            {
                int stream = (int) streamLong;
                long high = link.highWater[stream];
                if (high <= 0 || high <= link.covered[stream]) continue;
                try
                {
                    core.coverage(link.conn, stream, high);
                    link.covered[stream] = high;
                    coveragesSent++;
                }
                catch (NativeLmpException failure)
                {
                    if (failure.status() != NativeLmp.NOT_READY
                        && failure.status() != NativeLmp.NOT_FOUND)
                    {
                        coordinationErrors++;
                    }
                }
                catch (Throwable failure)
                {
                    coordinationErrors++;
                }
            }
        }
    }

    public void flushOutbound()
    {
        requireOwner();
        CoreServer.Outbound outbound;
        while ((outbound = core.pollOutbound()) != null)
        {
            outboundRecords++;
            boolean sent = false;
            try
            {
                sent = outboundSink.send(outbound.conn(), outbound.channel(), outbound.record());
            }
            catch (Throwable failure)
            {
                sent = false;
            }
            if (!sent) outboundDropped++;
        }
    }

    private static long pairKey(int publisherConn, int subscriberConn)
    {
        return ((long) publisherConn << 32) | (subscriberConn & 0xffffffffL);
    }

    private static boolean isCoveredStream(int stream)
    {
        return stream == NativeLmp.MOVEMENT_STREAM || stream == NativeLmp.BLOCK_STREAM
               || stream == NativeLmp.STATUS_STREAM;
    }

    public int connectionCount()
    {
        return byConn.size();
    }

    public int interestCount()
    {
        return interests.size();
    }

    public long connects() { return connects; }

    public long disconnects() { return disconnects; }

    public long inboundRecords() { return inboundRecords; }

    public long submissions() { return submissions; }

    public long verdictsAccepted() { return verdictsAccepted; }

    public long verdictsRejected() { return verdictsRejected; }

    public long invalidRecords() { return invalidRecords; }

    public long interestsAdded() { return interestsAdded; }

    public long interestsRemoved() { return interestsRemoved; }

    public long introductionsAttempted() { return introductionsAttempted; }

    public long introductionsCreated() { return introductionsCreated; }

    public long grantsIssued() { return grantsIssued; }

    public long coveragesSent() { return coveragesSent; }

    public long outboundRecords() { return outboundRecords; }

    public long outboundDropped() { return outboundDropped; }

    public long tickFailures() { return tickFailures; }

    public long coordinationErrors() { return coordinationErrors; }

    @Override
    public void close()
    {
        if (closed) return;
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP server session must be closed on its owner thread");
        closed = true;
        try
        {
            core.close();
        }
        catch (Throwable ignored)
        {
            coordinationErrors++;
        }
        byConn.clear();
        byEntity.clear();
        interests.clear();
        lastIntroduceAttempt.clear();
    }
}
