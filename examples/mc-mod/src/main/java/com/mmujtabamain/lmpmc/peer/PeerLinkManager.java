package com.mmujtabamain.lmpmc.peer;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.net.DelayHandler;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.server.network.EventLoopGroupHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Direct client-to-client peer-link transport (docs/spec/lmp.md section 10.2).
 * <p>
 * Uses Minecraft's own Netty event-loop/channel holder and its varint-21 frame codecs. A dialer sends the 4-byte
 * {@link #PEER_VERSION} as the first frame; the acceptor refuses any other first frame. Every later frame is one
 * channel byte plus one opaque LMP record (4..1200 bytes), copied and validated on the network thread and handed off as
 * an immutable {@link PeerEvent} through a bounded owner-thread inbox. No LMP record decoding, policy, native call or
 * Minecraft world access happens here or on Netty threads.
 */
public final class PeerLinkManager implements AutoCloseable
{
    public static final int PEER_VERSION = PeerProtocol.PEER_VERSION;
    public static final int HANDSHAKE_BYTES = PeerProtocol.HANDSHAKE_BYTES;
    public static final int PACKET_CEILING = PeerProtocol.PACKET_CEILING;
    public static final int MIN_RECORD_BYTES = PeerProtocol.MIN_RECORD_BYTES;
    public static final int MAX_RECORD_BYTES = PeerProtocol.MAX_RECORD_BYTES;
    public static final int MIN_CHANNEL = PeerProtocol.MIN_CHANNEL;
    public static final int MAX_CHANNEL = PeerProtocol.MAX_CHANNEL;
    public static final int MIN_FRAME_BYTES = PeerProtocol.MIN_FRAME_BYTES;
    public static final int MAX_FRAME_BYTES = PeerProtocol.MAX_FRAME_BYTES;
    public static final int DEFAULT_EVENT_CAPACITY = PeerProtocol.DEFAULT_EVENT_CAPACITY;
    public static final int DEFAULT_CONNECT_TIMEOUT_MILLIS =
            PeerProtocol.DEFAULT_CONNECT_TIMEOUT_MILLIS;

    private static final Logger LOGGER = LoggerFactory.getLogger("lmp-mc-peer");

    private final EventLoopGroupHolder loops;
    private final java.util.function.IntSupplier inboundDelayMs;
    private final java.util.function.IntSupplier outboundDelayMs;
    private final PeerEventInbox inbox;
    private final ConcurrentHashMap<Integer, Link> links = new ConcurrentHashMap<>();
    private final AtomicInteger nextLinkId = new AtomicInteger(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong invalidFrames = new AtomicLong();
    private final AtomicLong invalidSends = new AtomicLong();
    private final AtomicLong rejectedHandshakes = new AtomicLong();
    private final AtomicLong dialFailures = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private final AtomicLong sentFrames = new AtomicLong();
    private final Object listenLock = new Object();
    private volatile Channel listener;
    private volatile int port;

    public PeerLinkManager()
    {
        this(EventLoopGroupHolder.remote(true), DEFAULT_EVENT_CAPACITY, Thread.currentThread());
    }

    public PeerLinkManager(int eventCapacity)
    {
        this(EventLoopGroupHolder.remote(true), eventCapacity, Thread.currentThread());
    }

    public PeerLinkManager(int eventCapacity, Thread ownerThread)
    {
        this(EventLoopGroupHolder.remote(true), eventCapacity, ownerThread);
    }

    public PeerLinkManager(Thread ownerThread, int eventCapacity)
    {
        this(EventLoopGroupHolder.remote(true), eventCapacity, ownerThread);
    }

    public PeerLinkManager(Thread ownerThread)
    {
        this(EventLoopGroupHolder.remote(true), DEFAULT_EVENT_CAPACITY, ownerThread);
    }

    public PeerLinkManager(EventLoopGroupHolder loops, int eventCapacity, Thread ownerThread)
    {
        this(loops, eventCapacity, ownerThread, null, null);
    }

    public PeerLinkManager(EventLoopGroupHolder loops, int eventCapacity, Thread ownerThread,
                           java.util.function.IntSupplier inboundDelayMs,
                           java.util.function.IntSupplier outboundDelayMs)
    {
        this.loops = Objects.requireNonNull(loops, "loops");
        this.inboundDelayMs = inboundDelayMs;
        this.outboundDelayMs = outboundDelayMs;
        this.inbox = new PeerEventInbox(eventCapacity, ownerThread);
    }

    public static EventLoopGroupHolder defaultLoops()
    {
        return EventLoopGroupHolder.remote(true);
    }

    /**
     * Listens on all interfaces. {@code requestedPort} 0 picks an ephemeral port. Returns the bound port, or 0 when
     * disabled/failed; never throws and never leaves a listener behind on failure.
     */
    public int listen(int requestedPort)
    {
        return listen(null, requestedPort);
    }

    public int listen(int requestedPort, String bindAddress)
    {
        return listen(bindAddress, requestedPort);
    }

    public int listen(String bindAddress, int requestedPort)
    {
        if (closed.get()) return 0;
        if (requestedPort < 0 || requestedPort > 65535)
        {
            recordError();
            return 0;
        }
        synchronized (listenLock)
        {
            if (closed.get()) return 0;
            Channel previous = listener;
            listener = null;
            port = 0;
            if (previous != null) closeQuietly(previous);

            ChannelFuture bindFuture = null;
            try
            {
                InetSocketAddress address;
                if (bindAddress == null || bindAddress.isEmpty())
                {
                    address = new InetSocketAddress(requestedPort);
                }
                else
                {
                    address = new InetSocketAddress(InetAddress.getByName(bindAddress), requestedPort);
                }
                ServerBootstrap bootstrap = new ServerBootstrap()
                        .group(loops.eventLoopGroup())
                        .channel(loops.serverChannelCls())
                        .childOption(ChannelOption.TCP_NODELAY, true)
                        .childHandler(new ChannelInitializer<Channel>()
                        {
                            @Override
                            protected void initChannel(Channel channel)
                            {
                                accept(channel);
                            }
                        });
                bindFuture = bootstrap.bind(address);
                bindFuture.awaitUninterruptibly();
                if (!bindFuture.isSuccess())
                {
                    recordError();
                    LOGGER.warn(
                            "LMP peer listener could not bind on port {}: {}",
                            requestedPort, bindFuture.cause() == null ? "unknown error"
                                                                      : bindFuture.cause().toString()
                    );
                    closeQuietly(bindFuture.channel());
                    return 0;
                }
                Channel bound = bindFuture.channel();
                if (closed.get())
                {
                    closeQuietly(bound);
                    return 0;
                }
                int actualPort = ((InetSocketAddress) bound.localAddress()).getPort();
                listener = bound;
                port = actualPort;
                return actualPort;
            }
            catch (Throwable failure)
            {
                recordError();
                if (bindFuture != null) closeQuietly(bindFuture.channel());
                LOGGER.warn(
                        "LMP peer listener failed on port {}: {}", requestedPort,
                        failure.toString()
                );
                return 0;
            }
        }
    }

    public boolean isListening()
    {
        Channel current = listener;
        return !closed.get() && current != null && current.isActive();
    }

    public int port()
    {
        return closed.get() ? 0 : port;
    }

    public int localPort()
    {
        return port();
    }

    /** Dials an IPv4 endpoint (network-order int) for an introduction pair. Returns a link id. */
    public int dial(long pair, int ipv4, int targetPort)
    {
        if (closed.get()) return 0;
        int linkId = nextLinkId.getAndIncrement();
        if (targetPort < 0 || targetPort > 65535)
        {
            dialFailures.incrementAndGet();
            recordError();
            emitFailedDial(linkId, pair);
            return linkId;
        }
        try
        {
            byte[] bytes = {
                    (byte) (ipv4 >>> 24), (byte) (ipv4 >>> 16), (byte) (ipv4 >>> 8), (byte) ipv4
            };
            InetAddress address = InetAddress.getByAddress(bytes);
            return dialWithId(linkId, pair, new InetSocketAddress(address, targetPort));
        }
        catch (Throwable failure)
        {
            dialFailures.incrementAndGet();
            recordError();
            emitFailedDial(linkId, pair);
            return linkId;
        }
    }

    public int dial(long pair, String host, int targetPort)
    {
        if (closed.get()) return 0;
        int linkId = nextLinkId.getAndIncrement();
        if (host == null || host.isEmpty() || targetPort < 0 || targetPort > 65535)
        {
            dialFailures.incrementAndGet();
            recordError();
            emitFailedDial(linkId, pair);
            return linkId;
        }
        try
        {
            InetAddress address = InetAddress.getByName(host);
            return dialWithId(linkId, pair, new InetSocketAddress(address, targetPort));
        }
        catch (Throwable failure)
        {
            dialFailures.incrementAndGet();
            recordError();
            emitFailedDial(linkId, pair);
            return linkId;
        }
    }

    public int dial(long pair, InetSocketAddress address)
    {
        if (closed.get()) return 0;
        int linkId = nextLinkId.getAndIncrement();
        if (address == null || address.isUnresolved())
        {
            dialFailures.incrementAndGet();
            recordError();
            emitFailedDial(linkId, pair);
            return linkId;
        }
        return dialWithId(linkId, pair, address);
    }

    public int dial(InetSocketAddress address, long pair)
    {
        return dial(pair, address);
    }

    public int dial(String host, int targetPort, long pair)
    {
        return dial(pair, host, targetPort);
    }

    private int dialWithId(int linkId, long pair, InetSocketAddress address)
    {
        if (address.getPort() < 0 || address.getPort() > 65535)
        {
            dialFailures.incrementAndGet();
            recordError();
            emitFailedDial(linkId, pair);
            return linkId;
        }
        Link link = new Link(linkId, pair, true);
        links.put(linkId, link);
        if (closed.get())
        {
            link.localClose = true;
            emitClosed(link, true);
            return 0;
        }
        try
        {
            Bootstrap bootstrap = new Bootstrap()
                    .group(loops.eventLoopGroup())
                    .channel(loops.channelCls())
                    .option(ChannelOption.TCP_NODELAY, true)
                    .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, DEFAULT_CONNECT_TIMEOUT_MILLIS)
                    .handler(new ChannelInitializer<Channel>()
                    {
                        @Override
                        protected void initChannel(Channel channel)
                        {
                            installPipeline(channel, link);
                        }
                    });
            ChannelFuture connectFuture = bootstrap.connect(address);
            connectFuture.addListener(future ->
                                      {
                                          try
                                          {
                                              if (!future.isSuccess())
                                              {
                                                  dialFailures.incrementAndGet();
                                                  recordError();
                                                  emitClosed(link, false);
                                                  closeQuietly(connectFuture.channel());
                                              }
                                          }
                                          catch (Throwable failure)
                                          {
                                              recordError();
                                              emitClosed(link, false);
                                              closeQuietly(connectFuture.channel());
                                          }
                                      });
            return linkId;
        }
        catch (Throwable failure)
        {
            dialFailures.incrementAndGet();
            recordError();
            emitClosed(link, false);
            return linkId;
        }
    }

    private void accept(Channel channel)
    {
        Link link = null;
        try
        {
            if (closed.get())
            {
                closeQuietly(channel);
                return;
            }
            link = new Link(nextLinkId.getAndIncrement(), 0L, false);
            links.put(link.id, link);
            if (closed.get())
            {
                emitClosed(link, true);
                closeQuietly(channel);
                return;
            }
            installPipeline(channel, link);
        }
        catch (Throwable failure)
        {
            recordError();
            if (link != null) emitClosed(link, false);
            closeQuietly(channel);
        }
    }

    private void installPipeline(Channel channel, Link link)
    {
        try
        {
            boolean usable;
            synchronized (link)
            {
                usable = !closed.get() && !link.closedEvent.get();
                if (usable) link.channel = channel;
            }
            if (!usable)
            {
                emitClosed(link, false);
                closeQuietly(channel);
                return;
            }
            if (inboundDelayMs != null || outboundDelayMs != null)
            {
                DelayHandler.Direction inbound = inboundDelayMs == null ? null
                                                                        : new DelayHandler.Direction(inboundDelayMs);
                DelayHandler.Direction outbound = outboundDelayMs == null ? null
                                                                          : new DelayHandler.Direction(outboundDelayMs);
                channel.pipeline().addFirst(
                        DelayHandler.NAME,
                        new DelayHandler(inbound, outbound)
                );
            }
            channel.pipeline()
                   .addLast("lmp-peer-splitter", new Varint21FrameDecoder(null))
                   .addLast("lmp-peer-prepender", new Varint21LengthFieldPrepender())
                   .addLast("lmp-peer-handler", new Handler(link));
        }
        catch (Throwable failure)
        {
            recordError();
            emitClosed(link, false);
            closeQuietly(channel);
        }
    }

    /**
     * Sends one bounded, copied frame to an open link. Returns false when the link is unknown, not open, backpressured
     * or the frame is invalid; never throws.
     */
    public boolean send(int linkId, int channel, byte[] record)
    {
        try
        {
            if (record == null) return false;
            return send(linkId, new PeerFrame(channel, record));
        }
        catch (IllegalArgumentException invalid)
        {
            invalidSends.incrementAndGet();
            return false;
        }
        catch (Throwable failure)
        {
            recordError();
            return false;
        }
    }

    public boolean send(int linkId, int channel, OwnedBytes record)
    {
        try
        {
            if (record == null) return false;
            return send(linkId, new PeerFrame(channel, record));
        }
        catch (IllegalArgumentException invalid)
        {
            invalidSends.incrementAndGet();
            return false;
        }
        catch (Throwable failure)
        {
            recordError();
            return false;
        }
    }

    public boolean send(int linkId, PeerFrame frame)
    {
        if (frame == null || closed.get()) return false;
        Link link = links.get(linkId);
        if (link == null) return false;
        Channel channel;
        synchronized (link)
        {
            if (!link.opened || link.closedEvent.get()) return false;
            channel = link.channel;
        }
        if (channel == null || !channel.isActive() || !channel.isWritable()) return false;
        ByteBuf buffer = null;
        try
        {
            byte[] record = frame.recordBytes();
            buffer = channel.alloc().buffer(1 + record.length);
            buffer.writeByte(frame.channel());
            buffer.writeBytes(record);
            ChannelFuture future = channel.writeAndFlush(buffer);
            buffer = null;
            sentFrames.incrementAndGet();
            future.addListener(written ->
                               {
                                   try
                                   {
                                       if (!written.isSuccess()) recordError();
                                   }
                                   catch (Throwable failure)
                                   {
                                       recordError();
                                   }
                               });
            return true;
        }
        catch (Throwable failure)
        {
            if (buffer != null)
            {
                try
                {
                    buffer.release();
                }
                catch (Throwable ignored)
                {
                    // Best-effort cleanup only.
                }
            }
            recordError();
            return false;
        }
    }

    /** Closes one link; emits one graceful Closed event for an opened/dialed link. */
    public boolean hangup(int linkId)
    {
        try
        {
            Link link = links.get(linkId);
            if (link == null) return false;
            link.localClose = true;
            Channel channel;
            synchronized (link)
            {
                if (link.closedEvent.get()) return false;
                emitClosedLocked(link, true);
                channel = link.channel;
            }
            if (channel != null) closeQuietly(channel);
            return true;
        }
        catch (Throwable failure)
        {
            recordError();
            return false;
        }
    }

    public boolean isOpen(int linkId)
    {
        Link link = links.get(linkId);
        if (link == null || closed.get()) return false;
        synchronized (link)
        {
            return link.opened && !link.closedEvent.get();
        }
    }

    public int linkCount()
    {
        return links.size();
    }

    public int activeLinkCount()
    {
        int count = 0;
        for (Link link : links.values())
        {
            if (isOpen(link.id)) count++;
        }
        return count;
    }

    /** Closes the listener and every link; idempotent and failure-isolated. */
    @Override
    public void close()
    {
        if (!closed.compareAndSet(false, true)) return;
        Channel currentListener;
        synchronized (listenLock)
        {
            currentListener = listener;
            listener = null;
            port = 0;
        }
        if (currentListener != null) closeQuietly(currentListener);

        for (int pass = 0; pass < 4 && !links.isEmpty(); pass++)
        {
            for (Link link : new ArrayList<>(links.values()))
            {
                try
                {
                    link.localClose = true;
                    Channel channel;
                    synchronized (link)
                    {
                        emitClosedLocked(link, true);
                        channel = link.channel;
                    }
                    if (channel != null) closeQuietly(channel);
                }
                catch (Throwable failure)
                {
                    recordError();
                }
            }
        }
    }

    public boolean isClosed()
    {
        return closed.get();
    }

    // --- Owner-thread event delivery -------------------------------------------------------

    public int drain(int max, Consumer<PeerEvent> sink)
    {
        return inbox.drain(max, sink);
    }

    public int drainAll(Consumer<PeerEvent> sink)
    {
        return inbox.drainAll(sink);
    }

    public List<PeerEvent> drain(int max)
    {
        return inbox.drain(max);
    }

    public List<PeerEvent> drainAll()
    {
        return inbox.drainAll();
    }

    public PeerEvent pollEvent()
    {
        return inbox.poll();
    }

    public void requireOwnerThread()
    {
        inbox.requireOwnerThread();
    }

    public Thread ownerThread()
    {
        return inbox.ownerThread();
    }

    public PeerEventInbox inbox()
    {
        return inbox;
    }

    public int eventPendingCount()
    {
        return inbox.pendingCount();
    }

    public int pendingEventCount()
    {
        return inbox.pendingCount();
    }

    public int pendingCount()
    {
        return inbox.pendingCount();
    }

    public int eventCapacity()
    {
        return inbox.capacity();
    }

    public long eventOfferedCount()
    {
        return inbox.offeredCount();
    }

    public long offeredCount()
    {
        return inbox.offeredCount();
    }

    public long eventDroppedCount()
    {
        return inbox.droppedCount();
    }

    public long droppedCount()
    {
        return inbox.droppedCount();
    }

    public long eventProcessedCount()
    {
        return inbox.processedCount();
    }

    public long processedCount()
    {
        return inbox.processedCount();
    }

    public long eventErrorCount()
    {
        return inbox.errorCount();
    }

    public long errorCount()
    {
        return errors.get() + inbox.errorCount();
    }

    public long transportErrorCount()
    {
        return errors.get();
    }

    public long invalidFrameCount()
    {
        return invalidFrames.get();
    }

    public long invalidSendCount()
    {
        return invalidSends.get();
    }

    public long rejectedHandshakeCount()
    {
        return rejectedHandshakes.get();
    }

    public long dialFailureCount()
    {
        return dialFailures.get();
    }

    public long sentFrameCount()
    {
        return sentFrames.get();
    }

    // --- Link/handler internals ------------------------------------------------------------

    private void open(ChannelHandlerContext context, Link link)
    {
        boolean closeChannel = false;
        synchronized (link)
        {
            if (link.closedEvent.get())
            {
                closeChannel = true;
            }
            else if (closed.get())
            {
                emitClosedLocked(link, false);
                closeChannel = true;
            }
            else if (!context.channel().isActive())
            {
                emitClosedLocked(link, false);
                closeChannel = true;
            }
            else if (!link.opened)
            {
                link.opened = true;
                link.channel = context.channel();
                int ipv4 = 0;
                int remotePort = 0;
                try
                {
                    SocketAddress remote = context.channel().remoteAddress();
                    if (remote instanceof InetSocketAddress socketAddress)
                    {
                        remotePort = socketAddress.getPort();
                        InetAddress address = socketAddress.getAddress();
                        if (address instanceof Inet4Address)
                        {
                            byte[] bytes = address.getAddress();
                            ipv4 = ((bytes[0] & 0xFF) << 24)
                                   | ((bytes[1] & 0xFF) << 16)
                                   | ((bytes[2] & 0xFF) << 8)
                                   | (bytes[3] & 0xFF);
                        }
                    }
                }
                catch (Throwable failure)
                {
                    recordError();
                }
                inbox.offer(new PeerEvent.Connected(link.id, link.pair, ipv4, remotePort));
            }
        }
        if (closeChannel) closeQuietly(context.channel());
    }

    private void emitClosed(Link link, boolean graceful)
    {
        synchronized (link)
        {
            emitClosedLocked(link, graceful);
        }
    }

    private void emitClosedLocked(Link link, boolean graceful)
    {
        if (!link.closedEvent.compareAndSet(false, true)) return;
        links.remove(link.id, link);
        if (link.opened || link.dialer)
        {
            inbox.offer(new PeerEvent.Closed(link.id, link.pair, graceful));
        }
    }

    private void emitFailedDial(int linkId, long pair)
    {
        try
        {
            inbox.offer(new PeerEvent.Closed(linkId, pair, false));
        }
        catch (Throwable failure)
        {
            recordError();
        }
    }

    private void recordError()
    {
        errors.incrementAndGet();
    }

    private static void closeQuietly(Channel channel)
    {
        if (channel == null) return;
        try
        {
            ChannelFuture closeFuture = channel.close();
            if (channel.eventLoop() != null && !channel.eventLoop().inEventLoop())
            {
                closeFuture.awaitUninterruptibly(1_000);
            }
        }
        catch (Throwable ignored)
        {
            // Best-effort teardown only.
        }
    }

    private final class Link
    {
        final int id;
        final long pair;
        final boolean dialer;
        final AtomicBoolean closedEvent = new AtomicBoolean();
        volatile Channel channel;
        volatile boolean opened;
        volatile boolean localClose;

        Link(int id, long pair, boolean dialer)
        {
            this.id = id;
            this.pair = pair;
            this.dialer = dialer;
        }
    }

    private final class Handler extends SimpleChannelInboundHandler<ByteBuf>
    {
        private final Link link;
        private boolean handshakeComplete;

        Handler(Link link)
        {
            this.link = link;
        }

        @Override
        public void channelActive(ChannelHandlerContext context)
        {
            try
            {
                if (closed.get() || link.closedEvent.get())
                {
                    closeQuietly(context.channel());
                    return;
                }
                if (!link.dialer) return;
                ByteBuf version = context.alloc().buffer(HANDSHAKE_BYTES);
                version.writeInt(PEER_VERSION);
                ChannelFuture written = context.writeAndFlush(version);
                written.addListener(future ->
                                    {
                                        try
                                        {
                                            if (future.isSuccess())
                                            {
                                                open(context, link);
                                            }
                                            else
                                            {
                                                dialFailures.incrementAndGet();
                                                recordError();
                                                emitClosed(link, false);
                                                closeQuietly(context.channel());
                                            }
                                        }
                                        catch (Throwable failure)
                                        {
                                            recordError();
                                            emitClosed(link, false);
                                            closeQuietly(context.channel());
                                        }
                                    });
            }
            catch (Throwable failure)
            {
                recordError();
                emitClosed(link, false);
                closeQuietly(context.channel());
            }
        }

        @Override
        protected void channelRead0(ChannelHandlerContext context, ByteBuf frame)
        {
            try
            {
                if (closed.get() || link.closedEvent.get()) return;
                if (!link.dialer && !handshakeComplete)
                {
                    if (frame.readableBytes() != HANDSHAKE_BYTES)
                    {
                        rejectedHandshakes.incrementAndGet();
                        reject(context, link);
                        return;
                    }
                    int version = frame.readInt();
                    if (version != PEER_VERSION)
                    {
                        rejectedHandshakes.incrementAndGet();
                        reject(context, link);
                        return;
                    }
                    handshakeComplete = true;
                    open(context, link);
                    return;
                }

                int length = frame.readableBytes();
                if (!PeerProtocol.isValidFrameLength(length))
                {
                    invalidFrames.incrementAndGet();
                    return;
                }
                int channel = frame.readUnsignedByte();
                if (!PeerProtocol.isValidChannel(channel))
                {
                    invalidFrames.incrementAndGet();
                    return;
                }
                byte[] record = new byte[length - 1];
                frame.readBytes(record);
                OwnedBytes owned = new OwnedBytes(record);
                if (!closed.get() && !link.closedEvent.get())
                {
                    inbox.offer(new PeerEvent.Received(link.id, channel, owned));
                }
            }
            catch (Throwable failure)
            {
                // Malformed/hostile input must never break the event loop or other links.
                recordError();
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext context)
        {
            try
            {
                emitClosed(link, link.localClose);
            }
            catch (Throwable failure)
            {
                recordError();
            }
            try
            {
                super.channelInactive(context);
            }
            catch (Throwable failure)
            {
                recordError();
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable cause)
        {
            try
            {
                recordError();
                emitClosed(link, false);
                closeQuietly(context.channel());
            }
            catch (Throwable ignored)
            {
                // Failure isolation: never let teardown escape to Netty.
            }
        }
    }

    private void reject(ChannelHandlerContext context, Link link)
    {
        try
        {
            emitClosed(link, false);
        }
        finally
        {
            closeQuietly(context.channel());
        }
    }
}
