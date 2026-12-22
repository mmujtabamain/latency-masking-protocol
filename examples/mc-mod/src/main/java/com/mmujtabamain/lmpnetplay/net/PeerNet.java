package com.mmujtabamain.lmpnetplay.net;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.SimpleChannelInboundHandler;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.Varint21LengthFieldPrepender;
import net.minecraft.server.network.EventLoopGroupHolder;

/**
 * Direct client-to-client links, built from Minecraft's own networking (spec 10.2): the game's
 * Netty event loops and channel classes, and its varint-21 length framing. A link starts with
 * the 4-byte peer version from the dialer (the binding's connect data); each later frame is one
 * LMP record, prefixed by its channel byte. Netty threads only hand events to {@link Events}.
 */
public final class PeerNet {
	/** Link events, delivered on Netty threads: the receiver moves them to the game thread. */
	public interface Events {
		void connected(int link, long pair, int ipv4, int port);

		void received(int link, int channel, byte[] record);

		void closed(int link);
	}

	private final Events events;
	private final EventLoopGroupHolder loops = EventLoopGroupHolder.remote(true);
	private final Map<Integer, Channel> channels = new ConcurrentHashMap<>();
	private final AtomicInteger nextLink = new AtomicInteger(1);
	private Channel listener;
	private int port;

	/** Network simulation on every direct link: what this client sends is held this long (null: none). */
	public DelayHandler.Direction sendDelay;

	/** Network simulation on every direct link: what this client receives is held this long (null: none). */
	public DelayHandler.Direction receiveDelay;

	public PeerNet(Events events) {
		this.events = events;
	}

	/** Listens on all interfaces; {@code requested} 0 picks a free port. Returns the port, or 0. */
	public int listen(int requested) {
		try {
			ChannelFuture f = new ServerBootstrap()
				.group(loops.eventLoopGroup())
				.channel(loops.serverChannelCls())
				.childOption(ChannelOption.TCP_NODELAY, true)
				.childHandler(new ChannelInitializer<>() {
					@Override
					protected void initChannel(Channel ch) {
						pipeline(ch, nextLink.getAndIncrement(), 0, false);
					}
				})
				.bind(requested)
				.syncUninterruptibly();
			listener = f.channel();
			port = ((InetSocketAddress) listener.localAddress()).getPort();
			LmpNetplay.LOGGER.info("LMP peer listener on port {}", port);
			return port;
		} catch (Exception e) {
			LmpNetplay.LOGGER.warn("LMP peer listener could not start: {}", e.toString());
			return 0;
		}
	}

	public int port() {
		return port;
	}

	/** Opens a link to ipv4:port for introduction {@code pair}. */
	public void dial(long pair, int ipv4, int targetPort) {
		int link = nextLink.getAndIncrement();
		byte[] a = {(byte) (ipv4 >>> 24), (byte) (ipv4 >>> 16), (byte) (ipv4 >>> 8), (byte) ipv4};
		try {
			InetAddress address = InetAddress.getByAddress(a);
			new Bootstrap()
				.group(loops.eventLoopGroup())
				.channel(loops.channelCls())
				.option(ChannelOption.TCP_NODELAY, true)
				.option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 3000)
				.handler(new ChannelInitializer<>() {
					@Override
					protected void initChannel(Channel ch) {
						pipeline(ch, link, pair, true);
					}
				})
				.connect(new InetSocketAddress(address, targetPort))
				.addListener(f -> {
					if (!f.isSuccess()) events.closed(link);
				});
		} catch (Exception e) {
			events.closed(link);
		}
	}

	private void pipeline(Channel ch, int link, long pair, boolean dialer) {
		if (receiveDelay != null || sendDelay != null) ch.pipeline().addLast(DelayHandler.NAME, new DelayHandler(receiveDelay, sendDelay));
		ch.pipeline()
			.addLast("splitter", new Varint21FrameDecoder(null))
			.addLast("prepender", new Varint21LengthFieldPrepender())
			.addLast("lmp", new Handler(link, pair, dialer));
	}

	public boolean send(int link, int channel, byte[] record) {
		Channel ch = channels.get(link);
		if (ch == null || !ch.isActive() || !ch.isWritable()) return false;
		ByteBuf b = Unpooled.buffer(1 + record.length);
		b.writeByte(channel);
		b.writeBytes(record);
		ch.writeAndFlush(b);
		return true;
	}

	public void hangup(int link) {
		Channel ch = channels.remove(link);
		if (ch != null) ch.close();
	}

	public void close() {
		for (Channel ch : channels.values()) ch.close();
		channels.clear();
		if (listener != null) listener.close();
		listener = null;
	}

	private final class Handler extends SimpleChannelInboundHandler<ByteBuf> {
		private final int link;
		private final long pair;
		private final boolean dialer;
		private boolean opened;

		Handler(int link, long pair, boolean dialer) {
			this.link = link;
			this.pair = pair;
			this.dialer = dialer;
		}

		@Override
		public void channelActive(ChannelHandlerContext ctx) {
			if (!dialer) return;
			ByteBuf version = Unpooled.buffer(4).writeInt(Lmp.PEER_VERSION);
			ctx.writeAndFlush(version);
			open(ctx);
		}

		private void open(ChannelHandlerContext ctx) {
			opened = true;
			channels.put(link, ctx.channel());
			InetSocketAddress remote = (InetSocketAddress) ctx.channel().remoteAddress();
			byte[] a = remote.getAddress().getAddress();
			int ipv4 = a.length == 4 ? ((a[0] & 0xFF) << 24) | ((a[1] & 0xFF) << 16) | ((a[2] & 0xFF) << 8) | (a[3] & 0xFF) : 0;
			events.connected(link, pair, ipv4, remote.getPort());
		}

		@Override
		protected void channelRead0(ChannelHandlerContext ctx, ByteBuf in) {
			if (!opened) {
				// The acceptor's first frame must be the peer version; anything else is refused.
				if (in.readableBytes() != 4 || in.readInt() != Lmp.PEER_VERSION) {
					ctx.close();
					return;
				}
				open(ctx);
				return;
			}
			if (in.readableBytes() < 1 + Lmp.ENVELOPE || in.readableBytes() > 1 + Lmp.PACKET_CEILING) return;
			int channel = in.readUnsignedByte();
			byte[] record = new byte[in.readableBytes()];
			in.readBytes(record);
			events.received(link, channel, record);
		}

		@Override
		public void channelInactive(ChannelHandlerContext ctx) {
			if (channels.remove(link) != null || opened) events.closed(link);
		}

		@Override
		public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
			ctx.close();
		}
	}
}
