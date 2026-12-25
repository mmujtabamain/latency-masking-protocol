package com.mmujtabamain.lmpmc.lmp;

import com.mmujtabamain.lmpmc.capture.CaptureObservation;
import com.mmujtabamain.lmpmc.natives.*;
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
 * Owner-thread client preview session: upstream/peer transport glue around the ABI v2 client core, local observation
 * publication and pure preview policy event pump.
 *
 * <p>No protocol logic (grants, coverage, sequences, expiry, hello, probes) is implemented here;
 * the native core owns all of it. This class only routes bytes, maintains the publisher-side per-stream sequence
 * counter required by the Minecraft binding, and maps core events to the existing pure {@link PreviewPolicy}.</p>
 *
 * <p>The LMP on/off switch is live: disabling restores every preview through the policy, closes
 * peer links/listener, stops publishing and ignores inbound LMP payloads while off, and updates the core mode to 0 so a
 * later HELLO revokes server grants. The native core/session stays alive for the whole play join so enabling again
 * needs no rejoin.</p>
 */
public final class LmpClientSession implements AutoCloseable
{
    public interface UpstreamSender
    {
        boolean sendUpstream(int channel, byte[] record);

        boolean sendSeq(int stream, long sequence, byte[] element);
    }

    private static final int EXPECTED_COVERED_STREAMS = 3;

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
    private boolean enabled;
    private boolean modeDirty;
    private int peerPort;
    private long observationsPublished;
    private long observationsDropped;
    private long upstreamRecords;
    private long upstreamInvalid;
    private long upstreamIgnored;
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
        this.policy = new PreviewPolicy(
                environment, this.clock,
                PreviewPolicy.DEFAULT_PREVIEW_TTL_MILLIS
        );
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

    public boolean isEnabled()
    {
        return active && enabled;
    }

    public int peerPort()
    {
        return peerPort;
    }

    /** Preview policy while LMP is on; null while off so hooks let vanilla handle authority. */
    public PreviewPolicy policy()
    {
        return active && enabled ? policy : null;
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
        return start(requestedPort, now, true);
    }

    public boolean start(int requestedPort, long now, boolean startEnabled)
    {
        requireOwner();
        if (active) return true;
        if (!NativeLoader.isAvailable()) return false;
        PeerTransport createdTransport = null;
        try
        {
            int port = 0;
            if (startEnabled)
            {
                createdTransport = transportFactory.get();
                port = createdTransport.listen(requestedPort);
                if (port <= 0)
                {
                    peerPortFailures++;
                    createdTransport.close();
                    createdTransport = null;
                    return false;
                }
            }
            CoreClient createdCore = new CoreClient(
                    config, startEnabled ? mode : 0,
                    startEnabled ? port : 0
            );
            try
            {
                createdCore.start();
            }
            catch (Throwable failure)
            {
                createdCore.close();
                if (createdTransport != null) createdTransport.close();
                return false;
            }
            transport = createdTransport;
            core = createdCore;
            peerPort = port;
            enabled = startEnabled;
            active = true;
            modeDirty = false;
            drainAndService(now);
            return true;
        }
        catch (Throwable failure)
        {
            if (createdTransport != null) createdTransport.close();
            transport = null;
            core = null;
            active = false;
            enabled = false;
            modeDirty = false;
            peerPort = 0;
            return false;
        }
    }

    /**
     * Live on/off toggle on the owner thread. Disabling restores active previews immediately and closes peer transport;
     * enabling recreates the listener and updates the core mode. Returns true when the requested state is now active,
     * false on failure (fail closed).
     */
    public boolean setEnabled(boolean wantEnabled, long now)
    {
        requireOwner();
        if (!active || core == null) return false;
        if (enabled == wantEnabled) return true;
        if (!wantEnabled)
        {
            try
            {
                policy.onModeChange();
            }
            catch (Throwable failure)
            {
                policyFailures++;
            }
            closeTransport();
            peerPort = 0;
            enabled = false;
            boolean ok = true;
            try
            {
                applyMode(0, 0, now);
            }
            catch (Throwable failure)
            {
                upstreamInvalid++;
                modeDirty = !isWelcomed();
                ok = false;
            }
            safeService(now);
            handleDials();
            handleHangups();
            flushOutbound();
            return ok;
        }
        PeerTransport replacement = null;
        try
        {
            replacement = transportFactory.get();
            int port = replacement.listen(0);
            if (port <= 0)
            {
                peerPortFailures++;
                replacement.close();
                return false;
            }
            transport = replacement;
            peerPort = port;
            openLinks.clear();
            enabled = true;
            try
            {
                applyMode(mode, port, now);
            }
            catch (Throwable failure)
            {
                enabled = false;
                closeTransport();
                peerPort = 0;
                upstreamInvalid++;
                return false;
            }
            safeService(now);
            handleDials();
            handleHangups();
            processCoreEvents();
            flushOutbound();
            return true;
        }
        catch (Throwable failure)
        {
            peerPortFailures++;
            if (replacement != null && transport != replacement)
            {
                try
                {
                    replacement.close();
                }
                catch (Throwable ignored)
                {
                    // Best-effort cleanup only.
                }
            }
            enabled = false;
            closeTransport();
            peerPort = 0;
            return false;
        }
    }

    private void closeTransport()
    {
        PeerTransport current = transport;
        transport = null;
        openLinks.clear();
        if (current != null)
        {
            try
            {
                current.close();
            }
            catch (Throwable failure)
            {
                peerPortFailures++;
            }
        }
    }

    private boolean isWelcomed()
    {
        CoreClient current = core;
        if (current == null) return false;
        try
        {
            return current.state()[NativeLmp.CS_WELCOMED] != 0;
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    private boolean handshakeReady()
    {
        CoreClient current = core;
        if (current == null) return false;
        try
        {
            return current.state()[NativeLmp.CS_WELCOMED] != 0
                   && current.streams().size() >= EXPECTED_COVERED_STREAMS;
        }
        catch (Throwable failure)
        {
            return false;
        }
    }

    private int desiredMode()
    {
        return enabled ? mode : 0;
    }

    private int desiredPort()
    {
        return enabled ? peerPort : 0;
    }

    private void applyMode(int desiredMode, int desiredPort, long now)
    {
        core.setMode(desiredMode, desiredPort, now);
        modeDirty = !isWelcomed();
    }

    private void syncModeIfDirty(long now)
    {
        if (!modeDirty || core == null || !isWelcomed()) return;
        try
        {
            applyMode(desiredMode(), desiredPort(), now);
        }
        catch (Throwable failure)
        {
            upstreamInvalid++;
        }
    }

    public void onUpstreamRecord(int channel, byte[] record, long now)
    {
        requireOwner();
        if (!active || core == null) return;
        if (!enabled && handshakeReady())
        {
            upstreamIgnored++;
            return;
        }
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
        syncModeIfDirty(now);
        handleDials();
        handleHangups();
        if (enabled) processCoreEvents();
        flushOutbound();
    }

    public void onInboundSeq()
    {
        // The server never sends lmp-netplay:seq to clients; ignored by the client adapter.
        if (!enabled)
        {
            upstreamIgnored++;
            return;
        }
        upstreamInvalid++;
    }

    public boolean onObservation(CaptureObservation observation, long now)
    {
        requireOwner();
        if (!active || !enabled || core == null || observation == null) return false;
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

    /** Feeds this client's measured server RTT (microseconds) to the core; reported upstream. */
    public void setServerRtt(long rttMicros, long now)
    {
        requireOwner();
        if (!active || core == null || rttMicros < 0) return;
        try
        {
            core.setRtt(rttMicros, now);
        }
        catch (Throwable failure)
        {
            upstreamInvalid++;
        }
    }

    public void tick(long now)
    {
        requireOwner();
        if (!active || core == null) return;
        syncModeIfDirty(now);
        if (enabled)
        {
            int drained = 0;
            PeerTransport currentTransport = transport;
            if (currentTransport != null)
            {
                try
                {
                    drained = currentTransport.drainEvents(
                            256,
                            event -> handlePeerEvent(event, now)
                    );
                }
                catch (Throwable failure)
                {
                    peerEventErrors++;
                }
            }
            if (drained > 0)
            {
                safeService(now);
                handleDials();
                handleHangups();
                processCoreEvents();
                flushOutbound();
            }
            syncModeIfDirty(now);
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
        else
        {
            safeService(now);
            syncModeIfDirty(now);
            handleDials();
            handleHangups();
            flushOutbound();
        }
    }

    private void drainAndService(long now)
    {
        safeService(now);
        handleDials();
        handleHangups();
        if (enabled) processCoreEvents();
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
        if (!enabled) return;
        peerEvents++;
        try
        {
            if (event instanceof PeerEvent.Connected connected)
            {
                openLinks.add(connected.linkId());
                core.peerOpened(
                        connected.linkId(), connected.pair(), connected.ipv4(),
                        connected.port(), now
                );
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
                PeerTransport currentTransport = transport;
                if (!enabled || currentTransport == null)
                {
                    dialFailures++;
                    continue;
                }
                int link = currentTransport.dial(
                        dial.pair(), (int) dial.ipv4(),
                        (int) dial.port()
                );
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
                PeerTransport currentTransport = transport;
                if (currentTransport != null)
                {
                    try
                    {
                        currentTransport.hangup(link);
                    }
                    catch (Throwable failure)
                    {
                        peerEventErrors++;
                    }
                }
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
                    PeerTransport currentTransport = transport;
                    sent = enabled && currentTransport != null
                           && currentTransport.send(
                            outbound.conn(), outbound.channel(),
                            outbound.record()
                    );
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
        if (!enabled) return;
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
                        case NativeLmp.EVENT_PREVIEW -> policy.onPreview(
                                publisherId, stream,
                                event.sequence(), event.payload()
                        );
                        case NativeLmp.EVENT_EXPIRE -> policy.onExpire(
                                publisherId, stream,
                                event.sequence()
                        );
                        case NativeLmp.EVENT_DISCARD -> policy.onDiscard(publisherId, stream);
                        case NativeLmp.EVENT_CHECKPOINT -> policy.onCoverage(
                                publisherId, stream,
                                event.sequence()
                        );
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
     * World/respawn reset: restores policy state, tears down peer links and re-advertises a fresh ephemeral peer port
     * when enabled so no old link/route state leaks across the transition.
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
        closeTransport();
        openLinks.clear();
        if (!enabled)
        {
            peerPort = 0;
            try
            {
                applyMode(0, 0, now);
            }
            catch (Throwable failure)
            {
                upstreamInvalid++;
                return false;
            }
            safeService(now);
            handleDials();
            handleHangups();
            flushOutbound();
            return true;
        }
        try
        {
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
            modeDirty = !isWelcomed();
            drainAndService(now);
            return true;
        }
        catch (Throwable failure)
        {
            peerPortFailures++;
            closeTransport();
            peerPort = 0;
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

    public long upstreamIgnored()
    {
        return upstreamIgnored;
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
        enabled = false;
        modeDirty = false;
        PeerTransport currentTransport = transport;
        transport = null;
        if (currentTransport != null)
        {
            try
            {
                currentTransport.close();
            }
            catch (Throwable ignored)
            {
                peerPortFailures++;
            }
        }
        CoreClient currentCore = core;
        core = null;
        if (currentCore != null)
        {
            try
            {
                currentCore.close();
            }
            catch (Throwable ignored)
            {
                upstreamInvalid++;
            }
        }
    }
}
