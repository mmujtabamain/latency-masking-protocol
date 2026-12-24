package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.natives.CoreClient;
import com.mmujtabamain.lmpmc.natives.LmpConfig;
import com.mmujtabamain.lmpmc.natives.NativeLmp;
import com.mmujtabamain.lmpmc.natives.NativeLmpException;
import com.mmujtabamain.lmpmc.natives.NativeLoader;
import com.mmujtabamain.lmpmc.peer.PeerEvent;
import com.mmujtabamain.lmpmc.peer.PeerTransport;
import com.mmujtabamain.lmpmc.preview.PreviewClock;
import com.mmujtabamain.lmpmc.preview.PreviewElements;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment;
import com.mmujtabamain.lmpmc.preview.PreviewPolicy;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Owner-thread client preview session: upstream/peer transport glue around the ABI v2 client
 * core, local observation publication and pure preview policy event pump.
 *
 * <p>No protocol logic (grants, coverage, sequences, expiry, hello, probes) is implemented here;
 * the native core owns all of it. This class only routes bytes, maintains the publisher-side
 * per-stream sequence counter required by the Minecraft binding, and maps core events to the
 * existing pure {@link PreviewPolicy}.</p>
 */
public final class LmpClientSession implements AutoCloseable
{
    public interface UpstreamSender
    {
        boolean sendUpstream(int channel, byte[] record);

        boolean sendSeq(int stream, long sequence, byte[] element);
    }

    private final Thread ownerThread;
    private final LmpConfig config;
    private final int mode;
    private final PreviewEnvironment environment;
    private final PreviewClock clock;
    private final UpstreamSender upstream;
    private final Supplier<PeerTransport> transportFactory;
    private final PreviewPolicy policy;
    private final long[] publishedSequence = new long[8];
    private final Set<Integer> openLinks = new HashSet<>();

    private PeerTransport transport;
    private CoreClient core;
    private boolean active;
    private int peerPort;
    private long observationsPublished;
    private long observationsDropped;
    private long upstreamRecords;
    private long upstreamInvalid;
    private long peerEvents;
    private long peerEventErrors;
    private long outboundRecords;
    private long outboundDropped;
    private long dials;
    private long dialFailures;
    private long hangups;
    private long coreEvents;
    private long coreEventFailures;
    private long policyFailures;
    private long peerPortFailures;

    public LmpClientSession(LmpConfig config, int mode, PreviewEnvironment environment,
        PreviewClock clock, UpstreamSender upstream, Supplier<PeerTransport> transportFactory)
    {
        this.config = Objects.requireNonNull(config, "config");
        this.mode = mode;
        this.environment = Objects.requireNonNull(environment, "environment");
        this.clock = clock == null ? PreviewClock.SYSTEM : clock;
        this.upstream = Objects.requireNonNull(upstream, "upstream");
        this.transportFactory = Objects.requireNonNull(transportFactory, "transportFactory");
        this.ownerThread = Thread.currentThread();
        this.policy = new PreviewPolicy(environment, this.clock,
            PreviewPolicy.DEFAULT_PREVIEW_TTL_MILLIS);
    }

    public Thread ownerThread()
    {
        return ownerThread;
    }

    public boolean isOwnerThread()
    {
        return Thread.currentThread() == ownerThread;
    }

    public boolean isActive()
    {
        return active;
    }

    public int peerPort()
    {
        return peerPort;
    }

    public PreviewPolicy policy()
    {
        return policy;
    }

    public CoreClient core()
    {
        return core;
    }

    private void requireOwner()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP client session must be used on its owner thread");
    }

    public boolean start(int requestedPort, long now)
    {
        requireOwner();
        if (active) return true;
        if (!NativeLoader.isAvailable()) return false;
        PeerTransport createdTransport = null;
        try
        {
            createdTransport = transportFactory.get();
            int port = createdTransport.listen(requestedPort);
            if (port <= 0)
            {
                peerPortFailures++;
                createdTransport.close();
                return false;
            }
            CoreClient createdCore = new CoreClient(config, mode, port);
            try
            {
                createdCore.start();
            }
            catch (Throwable failure)
            {
                createdCore.close();
                createdTransport.close();
                return false;
            }
            transport = createdTransport;
            core = createdCore;
            peerPort = port;
            active = true;
            drainAndService(now);
            return true;
        }
        catch (Throwable failure)
        {
            if (createdTransport != null) createdTransport.close();
            transport = null;
            core = null;
            active = false;
            peerPort = 0;
            return false;
        }
    }

    public void onUpstreamRecord(int channel, byte[] record, long now)
    {
        requireOwner();
        if (!active || core == null) return;
        upstreamRecords++;
        try
        {
            core.receive(NativeLmp.UPSTREAM, channel, record, now);
        }
        catch (Throwable failure)
        {
            upstreamInvalid++;
            return;
        }
        safeService(now);
        handleDials();
        handleHangups();
        processCoreEvents();
        flushOutbound();
    }

    public void onInboundSeq() {
        // The server never sends lmp-netplay:seq to clients; ignored by the client adapter.
        upstreamInvalid++;
    }

    public boolean onObservation(CaptureObservation observation, long now)
    {
        requireOwner();
        if (!active || core == null || observation == null) return false;
        try
        {
            int stream = observation.streamId();
            if (!PreviewElements.isCoveredStream(stream)) return false;
            byte[] element = observation.encodeElement();
            if (element.length != PreviewElements.elementBytes(stream)) return false;
            long sequence = publishedSequence[stream] + 1L;
            try
            {
                core.publishCovered(stream, sequence, element, now);
            }
            catch (NativeLmpException failure)
            {
                observationsDropped++;
                return false;
            }
            publishedSequence[stream] = sequence;
            // Triggering vanilla packet is already sent before the owner sink runs; the upstream
            // sequence marker follows it, and peer preview frames are flushed after.
            upstream.sendSeq(stream, sequence, element);
            observationsPublished++;
            flushOutbound();
            return true;
        }
        catch (Throwable failure)
        {
            observationsDropped++;
            return false;
        }
    }

    public void tick(long now)
    {
        requireOwner();
        if (!active || core == null) return;
        int drained = 0;
        try
        {
            drained = transport.drainEvents(256, event -> handlePeerEvent(event, now));
        }
        catch (Throwable failure)
        {
            peerEventErrors++;
        }
        if (drained > 0)
        {
            safeService(now);
            handleDials();
            handleHangups();
            processCoreEvents();
            flushOutbound();
        }
        safeService(now);
        handleDials();
        handleHangups();
        processCoreEvents();
        flushOutbound();
        try
        {
            policy.tick();
        }
        catch (Throwable failure)
        {
            policyFailures++;
        }
    }

    private void drainAndService(long now)
    {
        safeService(now);
        handleDials();
        handleHangups();
        processCoreEvents();
        flushOutbound();
    }

    private void safeService(long now)
    {
        try
        {
            core.service(now);
        }
        catch (Throwable failure)
        {
            upstreamInvalid++;
        }
    }

    private void handlePeerEvent(PeerEvent event, long now)
    {
        peerEvents++;
        try
        {
            if (event instanceof PeerEvent.Connected connected)
            {
                openLinks.add(connected.linkId());
                core.peerOpened(connected.linkId(), connected.pair(), connected.ipv4(),
                    connected.port(), now);
            }
            else if (event instanceof PeerEvent.Received received)
            {
                core.receive(received.linkId(), received.channel(), received.recordBytes(), now);
            }
            else if (event instanceof PeerEvent.Closed closed)
            {
                openLinks.remove(closed.linkId());
                core.peerClosed(closed.linkId(), now);
            }
        }
        catch (Throwable failure)
        {
            peerEventErrors++;
        }
    }

    private void handleDials()
    {
        try
        {
            CoreClient.Dial dial;
            while ((dial = core.pollDial()) != null)
            {
                dials++;
                int link = transport.dial(dial.pair(), (int) dial.ipv4(), (int) dial.port());
                if (link <= 0) dialFailures++;
            }
        }
        catch (Throwable failure)
        {
            dialFailures++;
        }
    }

    private void handleHangups()
    {
        try
        {
            int link;
            while ((link = core.pollHangup()) != 0)
            {
                hangups++;
                openLinks.remove(link);
                transport.hangup(link);
            }
        }
        catch (Throwable failure)
        {
            hangups++;
        }
    }

    private void flushOutbound()
    {
        try
        {
            CoreClient.Outbound outbound;
            while ((outbound = core.pollOutbound()) != null)
            {
                outboundRecords++;
                boolean sent;
                if (outbound.conn() == NativeLmp.UPSTREAM)
                {
                    sent = upstream.sendUpstream(outbound.channel(), outbound.record());
                }
                else
                {
                    sent = transport.send(outbound.conn(), outbound.channel(),
                        outbound.record());
                }
                if (!sent) outboundDropped++;
            }
        }
        catch (Throwable failure)
        {
            outboundDropped++;
        }
    }

    private void processCoreEvents()
    {
        try
        {
            CoreClient.Event event;
            while ((event = core.pollEvent()) != null)
            {
                coreEvents++;
                int stream = (int) event.stream();
                if (!PreviewElements.isCoveredStream(stream)) continue;
                int publisherId = core.playerOf(event.session());
                if (publisherId <= 0) continue;
                try
                {
                    switch (event.type())
                    {
                        case NativeLmp.EVENT_PREVIEW -> policy.onPreview(publisherId, stream,
                            event.sequence(), event.payload());
                        case NativeLmp.EVENT_EXPIRE -> policy.onExpire(publisherId, stream,
                            event.sequence());
                        case NativeLmp.EVENT_DISCARD -> policy.onDiscard(publisherId, stream);
                        case NativeLmp.EVENT_CHECKPOINT -> policy.onCoverage(publisherId, stream,
                            event.sequence());
                        default ->
                        {
                            // Decided-operation events (stream 2) and baselines are not part of
                            // the reduced preview surface.
                        }
                    }
                }
                catch (Throwable failure)
                {
                    coreEventFailures++;
                }
            }
        }
        catch (Throwable failure)
        {
            coreEventFailures++;
        }
    }

    /**
     * World/respawn reset: restores policy state, tears down peer links and re-advertises a fresh
     * ephemeral peer port so no old link/route state leaks across the transition.
     */
    public boolean resetPeerLinksForWorldChange(long now)
    {
        requireOwner();
        if (!active || core == null) return false;
        try
        {
            policy.onRespawn();
        }
        catch (Throwable failure)
        {
            policyFailures++;
        }
        try
        {
            if (transport != null) transport.close();
            transport = null;
            openLinks.clear();
            int peersBits = NativeLmp.MODE_PEERS | NativeLmp.MODE_MESH | NativeLmp.MODE_RANDOM;
            core.setMode(mode & ~peersBits, 0, now);
            flushOutbound();
            PeerTransport replacement = transportFactory.get();
            int port = replacement.listen(0);
            if (port <= 0)
            {
                peerPortFailures++;
                replacement.close();
                peerPort = 0;
                policy.onDisconnect();
                return false;
            }
            transport = replacement;
            peerPort = port;
            core.setMode(mode, port, now);
            drainAndService(now);
            return true;
        }
        catch (Throwable failure)
        {
            peerPortFailures++;
            return false;
        }
    }

    public long observationsPublished()
    {
        return observationsPublished;
    }

    public long observationsDropped()
    {
        return observationsDropped;
    }

    public long upstreamRecords()
    {
        return upstreamRecords;
    }

    public long upstreamInvalid()
    {
        return upstreamInvalid;
    }

    public long peerEvents()
    {
        return peerEvents;
    }

    public long peerEventErrors()
    {
        return peerEventErrors;
    }

    public long outboundRecords()
    {
        return outboundRecords;
    }

    public long outboundDropped()
    {
        return outboundDropped;
    }

    public long dials()
    {
        return dials;
    }

    public long dialFailures()
    {
        return dialFailures;
    }

    public long hangups()
    {
        return hangups;
    }

    public long coreEvents()
    {
        return coreEvents;
    }

    public long coreEventFailures()
    {
        return coreEventFailures;
    }

    public long policyFailures()
    {
        return policyFailures;
    }

    public long peerPortFailures()
    {
        return peerPortFailures;
    }

    @Override
    public void close()
    {
        if (!active && core == null && transport == null) return;
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP client session must be closed on its owner thread");
        active = false;
        try
        {
            policy.onDisconnect();
        }
        catch (Throwable ignored)
        {
            policyFailures++;
        }
        openLinks.clear();
        peerPort = 0;
        if (transport != null)
        {
            try
            {
                transport.close();
            }
            catch (Throwable ignored)
            {
                peerPortFailures++;
            }
            transport = null;
        }
        if (core != null)
        {
            try
            {
                core.close();
            }
            catch (Throwable ignored)
            {
                upstreamInvalid++;
            }
            core = null;
        }
    }
}
