package com.mmujtabamain.lmpmc.natives;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Thin owner-thread wrapper over the LMP ABI v2 client core.
 *
 * <p>Every native mutation automatically drains the native outbox, dial/hangup queues and event
 * queue into bounded Java queues so the core never backs up and no native handle escapes the owner thread. No protocol
 * policy is implemented here.</p>
 */
public final class CoreClient implements AutoCloseable
{
    public static final int MAX_OUTBOUND_QUEUE = 4096;
    public static final int MAX_EVENT_QUEUE = 1024;
    public static final int MAX_DIAL_QUEUE = 256;
    public static final int MAX_HANGUP_QUEUE = 256;

    private final Thread ownerThread;
    private final ArrayDeque<Outbound> outbound = new ArrayDeque<>();
    private final ArrayDeque<Event> events = new ArrayDeque<>();
    private final ArrayDeque<Dial> dials = new ArrayDeque<>();
    private final ArrayDeque<Integer> hangups = new ArrayDeque<>();
    private long handle;
    private boolean closed;
    private long droppedOutbound;
    private long droppedEvents;
    private long droppedDials;
    private long droppedHangups;
    private long drainErrors;
    private long lastErrorStatus;

    private final int[] outMeta = new int[2];
    private final byte[] outBuffer = new byte[NativeLmp.PACKET_CEILING];
    private final long[] eventMeta = new long[NativeLmp.EVENT_META_WORDS];
    private final byte[] eventPayload = new byte[256];

    public CoreClient(LmpConfig config, int mode, int peerPort)
    {
        if (config == null) throw new IllegalArgumentException("config");
        if (!NativeLoader.isAvailable())
        {
            throw new IllegalStateException("LMP native library unavailable: "
                                            + NativeLoader.failureReason());
        }
        this.ownerThread = Thread.currentThread();
        this.handle = NativeLmp.createClient(config.toNative(), mode, peerPort);
        if (this.handle == 0) throw new NativeLmpException("createClient", NativeLmp.INTERNAL);
    }

    public Thread ownerThread()
    {
        return ownerThread;
    }

    public boolean isClosed()
    {
        return closed;
    }

    public boolean isOwnerThread()
    {
        return Thread.currentThread() == ownerThread;
    }

    private void requireOwner()
    {
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP client core must be called on its owner thread");
        if (closed || handle == 0) throw new IllegalStateException("LMP client core is closed");
    }

    public void start()
    {
        requireOwner();
        int status = NativeLmp.clientStart(handle);
        afterMutation();
        NativeLmpException.check(status, "clientStart");
    }

    public void setMode(int mode, int peerPort, long now)
    {
        requireOwner();
        int status = NativeLmp.clientSetMode(handle, mode, peerPort, now);
        afterMutation();
        NativeLmpException.check(status, "clientSetMode");
    }

    public void setRtt(long rttMicros, long now)
    {
        requireOwner();
        int status = NativeLmp.clientSetRtt(handle, rttMicros, now);
        afterMutation();
        NativeLmpException.check(status, "clientSetRtt");
    }

    public void service(long now)
    {
        requireOwner();
        int status = NativeLmp.clientService(handle, now);
        afterMutation();
        NativeLmpException.check(status, "clientService");
    }

    public void receive(int conn, int channel, byte[] record, long now)
    {
        requireOwner();
        if (record == null) throw new IllegalArgumentException("record");
        int status = NativeLmp.clientReceive(handle, conn, channel, record, record.length, now);
        afterMutation();
        NativeLmpException.check(status, "clientReceive");
    }

    public void peerOpened(int link, long pair, int ipv4, int port, long now)
    {
        requireOwner();
        int status = NativeLmp.clientPeerOpened(handle, link, pair, ipv4, port, now);
        afterMutation();
        NativeLmpException.check(status, "clientPeerOpened");
    }

    public void peerClosed(int link, long now)
    {
        requireOwner();
        int status = NativeLmp.clientPeerClosed(handle, link, now);
        afterMutation();
        NativeLmpException.check(status, "clientPeerClosed");
    }

    public int publishCovered(long stream, long newest, byte[] element, long now)
    {
        requireOwner();
        if (element == null) throw new IllegalArgumentException("element");
        int[] sent = new int[1];
        int status = NativeLmp.clientPublishCovered(
                handle, stream, newest, element, element.length,
                now, sent
        );
        afterMutation();
        NativeLmpException.check(status, "clientPublishCovered");
        return sent[0];
    }

    public int previewCovered(long stream, long group, long newest, int element, byte[] payload)
    {
        requireOwner();
        if (payload == null) throw new IllegalArgumentException("payload");
        int[] sent = new int[1];
        int status = NativeLmp.clientPreviewCovered(
                handle, stream, group, newest, element, payload,
                payload.length, sent
        );
        afterMutation();
        NativeLmpException.check(status, "clientPreviewCovered");
        return sent[0];
    }

    public void coveredCheckpoint(long stream, long publisher, long coverage, long now)
    {
        requireOwner();
        int status = NativeLmp.clientCoveredCheckpoint(handle, stream, publisher, coverage, now);
        afterMutation();
        NativeLmpException.check(status, "clientCoveredCheckpoint");
    }

    public int playerOf(long session)
    {
        requireOwner();
        return NativeLmp.clientPlayerOf(handle, session);
    }

    public long sessionOf(int player)
    {
        requireOwner();
        return NativeLmp.clientSessionOf(handle, player);
    }

    public int publisherCount(long stream)
    {
        requireOwner();
        return NativeLmp.clientPublisherCount(handle, stream);
    }

    public PublisherRow publisherInfoBySession(long stream, long session)
    {
        requireOwner();
        long[] out = new long[NativeLmp.PUBLISHER_WORDS];
        int status = NativeLmp.clientPublisherInfoBySession(handle, stream, session, out);
        if (status == 0) return null;
        if (status < 0) throw new NativeLmpException("clientPublisherInfoBySession", status);
        return new PublisherRow(
                out[NativeLmp.PUB_SESSION], out[NativeLmp.PUB_COVERAGE],
                out[NativeLmp.PUB_NEWEST], out[NativeLmp.PUB_LAST_RELAYED]
        );
    }

    public PublisherLatest publisherLatest(long stream, long session, long now)
    {
        requireOwner();
        byte[] buffer = new byte[NativeLmp.MAX_ELEMENT * 3];
        long[] sequence = new long[1];
        int[] length = new int[1];
        int status = NativeLmp.clientPublisherLatest(
                handle, stream, session, now, buffer, sequence,
                length
        );
        if (status == 0) return null;
        if (status < 0) throw new NativeLmpException("clientPublisherLatest", status);
        int len = length[0];
        if (len < 0 || len > buffer.length) throw new NativeLmpException(
                "clientPublisherLatest",
                NativeLmp.INTERNAL
        );
        return new PublisherLatest(sequence[0], Arrays.copyOf(buffer, len));
    }

    public byte[] publisherElement(long stream, long session, long sequence)
    {
        requireOwner();
        byte[] buffer = new byte[NativeLmp.MAX_ELEMENT];
        int[] length = new int[1];
        int status = NativeLmp.clientPublisherElement(
                handle, stream, session, sequence, buffer,
                length
        );
        if (status == 0) return null;
        if (status < 0) throw new NativeLmpException("clientPublisherElement", status);
        int len = length[0];
        if (len < 0 || len > buffer.length) throw new NativeLmpException(
                "clientPublisherElement",
                NativeLmp.INTERNAL
        );
        return Arrays.copyOf(buffer, len);
    }

    public long[] state()
    {
        requireOwner();
        long[] out = new long[NativeLmp.CLIENT_STATE_WORDS];
        int status = NativeLmp.clientState(handle, out);
        NativeLmpException.check(status, "clientState");
        return out;
    }

    public long recentLead(long now)
    {
        requireOwner();
        return NativeLmp.clientRecentLead(handle, now);
    }

    public List<StreamRow> streams()
    {
        requireOwner();
        long[] out = new long[64 * NativeLmp.STREAM_WORDS];
        int rows = NativeLmp.clientStreams(handle, out);
        if (rows < 0) throw new NativeLmpException("clientStreams", rows);
        List<StreamRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
        {
            int o = i * NativeLmp.STREAM_WORDS;
            result.add(new StreamRow(out[o], out[o + 1], out[o + 2], out[o + 3], out[o + 4]));
        }
        return result;
    }

    public List<ClientGrantRow> grants()
    {
        requireOwner();
        long[] out = new long[256 * NativeLmp.CLIENT_GRANT_WORDS];
        int rows = NativeLmp.clientGrants(handle, out);
        if (rows < 0) throw new NativeLmpException("clientGrants", rows);
        List<ClientGrantRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
        {
            int o = i * NativeLmp.CLIENT_GRANT_WORDS;
            result.add(new ClientGrantRow(
                    out[o], out[o + 1], out[o + 2], out[o + 3],
                    out[o + 4], out[o + 5]
            ));
        }
        return result;
    }

    public List<ClientLinkRow> links()
    {
        requireOwner();
        long[] out = new long[64 * NativeLmp.CLIENT_LINK_WORDS];
        int rows = NativeLmp.clientLinks(handle, out);
        if (rows < 0) throw new NativeLmpException("clientLinks", rows);
        List<ClientLinkRow> result = new ArrayList<>(Math.max(rows, 0));
        for (int i = 0; i < rows; i++)
        {
            int o = i * NativeLmp.CLIENT_LINK_WORDS;
            result.add(new ClientLinkRow(
                    out[o], out[o + 1], out[o + 2], out[o + 3] != 0,
                    out[o + 4] != 0, out[o + 5], out[o + 6]
            ));
        }
        return result;
    }

    public Outbound pollOutbound()
    {
        requireOwner();
        return outbound.poll();
    }

    public Event pollEvent()
    {
        requireOwner();
        return events.poll();
    }

    public Dial pollDial()
    {
        requireOwner();
        return dials.poll();
    }

    /** Returns the next hangup link/conn id, or 0 when none is queued. */
    public int pollHangup()
    {
        requireOwner();
        Integer value = hangups.poll();
        return value == null ? 0 : value;
    }

    public int pendingOutboundCount()
    {
        return outbound.size();
    }

    public int pendingEventCount()
    {
        return events.size();
    }

    public int pendingDialCount()
    {
        return dials.size();
    }

    public int pendingHangupCount()
    {
        return hangups.size();
    }

    public long droppedOutboundCount()
    {
        return droppedOutbound;
    }

    public long droppedEventCount()
    {
        return droppedEvents;
    }

    public long droppedDialCount()
    {
        return droppedDials;
    }

    public long droppedHangupCount()
    {
        return droppedHangups;
    }

    public long drainErrorCount()
    {
        return drainErrors;
    }

    public long lastErrorStatus()
    {
        return lastErrorStatus;
    }

    private void afterMutation()
    {
        if (!closed && handle != 0) drainNative();
    }

    private void drainNative()
    {
        long[] dialOut = new long[4];
        for (int guard = 0; guard < 4096; guard++)
        {
            int status = NativeLmp.clientNextDial(handle, dialOut);
            if (status == 0) break;
            if (status != 1)
            {
                recordDrainError(status);
                break;
            }
            enqueueDial(new Dial(dialOut[0], dialOut[1], dialOut[2], dialOut[3]));
        }

        for (int guard = 0; guard < 4096; guard++)
        {
            int link = NativeLmp.clientNextHangup(handle);
            if (link == 0) break;
            if (link < 0)
            {
                recordDrainError(link);
                break;
            }
            if (hangups.size() >= MAX_HANGUP_QUEUE)
            {
                droppedHangups++;
                continue;
            }
            hangups.add(link);
        }

        for (int guard = 0; guard < 8192; guard++)
        {
            int length = NativeLmp.clientPollOut(handle, outMeta, outBuffer);
            if (length == 0) break;
            if (length < 0)
            {
                recordDrainError(length);
                break;
            }
            byte[] record = Arrays.copyOf(outBuffer, length);
            Outbound item = new Outbound(outMeta[0], outMeta[1], record);
            if (outbound.size() >= MAX_OUTBOUND_QUEUE)
            {
                droppedOutbound++;
                continue;
            }
            outbound.add(item);
        }

        for (int guard = 0; guard < 4096; guard++)
        {
            int status = NativeLmp.clientPollEvent(handle, eventMeta, eventPayload);
            if (status == 0) break;
            if (status != 1)
            {
                recordDrainError(status);
                break;
            }
            int length = (int) eventMeta[NativeLmp.EV_PAYLOAD_LEN];
            if (length < 0 || length > eventPayload.length)
            {
                recordDrainError(NativeLmp.INTERNAL);
                continue;
            }
            byte[] payload = Arrays.copyOf(eventPayload, length);
            Event event = new Event(eventMeta, payload);
            if (events.size() >= MAX_EVENT_QUEUE)
            {
                droppedEvents++;
                continue;
            }
            events.add(event);
        }
    }

    private void recordDrainError(int status)
    {
        drainErrors++;
        lastErrorStatus = status;
    }

    private void enqueueDial(Dial dial)
    {
        if (dials.size() >= MAX_DIAL_QUEUE)
        {
            droppedDials++;
            return;
        }
        dials.add(dial);
    }

    @Override
    public void close()
    {
        if (closed) return;
        if (Thread.currentThread() != ownerThread)
            throw new IllegalStateException("LMP client core must be destroyed on its owner thread");
        closed = true;
        long current = handle;
        handle = 0;
        if (current != 0) NativeLmp.destroyClient(current);
        outbound.clear();
        events.clear();
        dials.clear();
        hangups.clear();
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

    public record Event(int type, int flags, long stream, long session, long sequence,
                        long revision, int outcome, boolean matched, boolean changed, long lead, int element,
                        byte[] payload)
    {
        Event(long[] meta, byte[] payload)
        {
            this(
                    (int) meta[NativeLmp.EV_TYPE], (int) meta[NativeLmp.EV_FLAGS],
                    meta[NativeLmp.EV_STREAM], meta[NativeLmp.EV_SESSION],
                    meta[NativeLmp.EV_SEQUENCE], meta[NativeLmp.EV_REVISION],
                    (int) meta[NativeLmp.EV_OUTCOME], meta[NativeLmp.EV_MATCHED] != 0,
                    meta[NativeLmp.EV_CHANGED] != 0, meta[NativeLmp.EV_LEAD],
                    (int) meta[NativeLmp.EV_ELEMENT], payload.clone()
            );
        }

        public Event
        {
            payload = payload == null ? new byte[0] : payload.clone();
        }

        @Override
        public byte[] payload()
        {
            return payload.clone();
        }
    }

    public record Dial(long pair, long ipv4, long port, long partner)
    {
    }

    public record PublisherRow(long session, long coverage, long newest, long lastRelayed)
    {
    }

    public record PublisherLatest(long sequence, byte[] element)
    {
        public PublisherLatest
        {
            element = element == null ? new byte[0] : element.clone();
        }

        @Override
        public byte[] element()
        {
            return element.clone();
        }
    }

    public record StreamRow(long stream, long policy, long payloadBound, long element, long publishers)
    {
    }

    public record ClientGrantRow(long id, long publisher, long subscriber, long group,
                                 long leaseUntil, long lastPreview)
    {
    }

    public record ClientLinkRow(long conn, long session, long pair, boolean ready,
                                boolean outbound, long rtt, long lastUsed)
    {
    }
}
