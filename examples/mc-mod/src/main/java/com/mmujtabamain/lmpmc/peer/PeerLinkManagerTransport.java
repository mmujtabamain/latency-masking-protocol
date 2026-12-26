package com.mmujtabamain.lmpmc.peer;

import java.util.function.Consumer;

/** Adapts {@link PeerLinkManager} to the owner-thread {@link PeerTransport} boundary. */
public final class PeerLinkManagerTransport implements PeerTransport
{
    private final PeerLinkManager manager;

    public PeerLinkManagerTransport(PeerLinkManager manager)
    {
        this.manager = java.util.Objects.requireNonNull(manager, "manager");
    }

    public static PeerLinkManagerTransport create()
    {
        return new PeerLinkManagerTransport(new PeerLinkManager());
    }

    public static PeerLinkManagerTransport create(java.util.function.IntSupplier inboundDelayMs,
                                                  java.util.function.IntSupplier outboundDelayMs)
    {
        return new PeerLinkManagerTransport(new PeerLinkManager(
                PeerLinkManager.defaultLoops(), PeerLinkManager.DEFAULT_EVENT_CAPACITY,
                Thread.currentThread(), inboundDelayMs, outboundDelayMs
        ));
    }

    @Override
    public int listen(int requestedPort)
    {
        return manager.listen(requestedPort);
    }

    @Override
    public int port()
    {
        return manager.port();
    }

    @Override
    public int dial(long pair, int ipv4, int targetPort)
    {
        return manager.dial(pair, ipv4, targetPort);
    }

    @Override
    public boolean send(int link, int channel, byte[] record)
    {
        return manager.send(link, channel, record);
    }

    @Override
    public boolean hangup(int link)
    {
        return manager.hangup(link);
    }

    @Override
    public int drainEvents(int max, Consumer<PeerEvent> sink)
    {
        return manager.drain(max, sink);
    }

    @Override
    public void close()
    {
        manager.close();
    }
}
