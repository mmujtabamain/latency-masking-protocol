package com.mmujtabamain.lmpmc.peer;

import java.util.function.Consumer;

/** Narrow owner-thread transport boundary used by the LMP client session. */
public interface PeerTransport
{
    int listen(int requestedPort);

    int port();

    int dial(long pair, int ipv4, int targetPort);

    boolean send(int link, int channel, byte[] record);

    boolean hangup(int link);

    int drainEvents(int max, Consumer<PeerEvent> sink);

    void close();
}
