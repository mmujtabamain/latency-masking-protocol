package com.mmujtabamain.lmpnetplay.net;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.concurrent.ScheduledFuture;
import java.util.ArrayDeque;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

/**
 * Network simulation at the transport: holds every inbound or outbound message of a Netty
 * channel for a configurable delay plus a random jitter. Installed first in the pipeline it
 * delays raw bytes, so every packet is affected, not only LMP or movement. Delay and jitter are
 * read per message, so a change applies at once. Each direction is one queue released in order
 * (the stream is TCP): a message never leaves before the one ahead of it.
 */
public final class DelayHandler extends ChannelDuplexHandler {
	public static final String NAME = "lmp_netplay_delay";

	/** Delay and jitter of one direction, in milliseconds; a null direction is not delayed. */
	public record Direction(IntSupplier delayMs, IntSupplier jitterMs) {
		int draw() {
			int d = Math.max(0, delayMs.getAsInt());
			int j = jitterMs == null ? 0 : Math.max(0, jitterMs.getAsInt());
			return j == 0 ? d : d + ThreadLocalRandom.current().nextInt(j + 1);
		}
	}

	private record Held(long due, Object msg, ChannelPromise promise) {
	}

	private final Direction inbound;
	private final Direction outbound;
	private final ArrayDeque<Held> in = new ArrayDeque<>();
	private final ArrayDeque<Held> out = new ArrayDeque<>();
	private ScheduledFuture<?> inTimer;
	private ScheduledFuture<?> outTimer;

	public DelayHandler(Direction inbound, Direction outbound) {
		this.inbound = inbound;
		this.outbound = outbound;
	}

	/** Due time in nanoseconds: now + delay, never before the previous message's (FIFO). */
	static long due(long now, int delayMs, long lastDue) {
		return Math.max(now + delayMs * 1_000_000L, lastDue);
	}

	@Override
	public void channelRead(ChannelHandlerContext ctx, Object msg) {
		int d = inbound == null ? 0 : inbound.draw();
		if (d == 0 && in.isEmpty()) {
			ctx.fireChannelRead(msg);
			return;
		}
		long now = System.nanoTime();
		in.add(new Held(due(now, d, in.isEmpty() ? 0 : in.peekLast().due), msg, null));
		if (inTimer == null) releaseIn(ctx);
	}

	@Override
	public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
		int d = outbound == null ? 0 : outbound.draw();
		if (d == 0 && out.isEmpty()) {
			ctx.write(msg, promise);
			return;
		}
		long now = System.nanoTime();
		out.add(new Held(due(now, d, out.isEmpty() ? 0 : out.peekLast().due), msg, promise));
		if (outTimer == null) releaseOut(ctx);
	}

	private void releaseIn(ChannelHandlerContext ctx) {
		inTimer = null;
		long now = System.nanoTime();
		boolean any = false;
		while (!in.isEmpty() && in.peek().due <= now) {
			ctx.fireChannelRead(in.poll().msg);
			any = true;
		}
		if (any) ctx.fireChannelReadComplete();
		if (!in.isEmpty()) inTimer = ctx.executor().schedule(() -> releaseIn(ctx), in.peek().due - now, TimeUnit.NANOSECONDS);
	}

	private void releaseOut(ChannelHandlerContext ctx) {
		outTimer = null;
		long now = System.nanoTime();
		boolean any = false;
		while (!out.isEmpty() && out.peek().due <= now) {
			Held h = out.poll();
			ctx.write(h.msg, h.promise);
			any = true;
		}
		if (any) ctx.flush();
		if (!out.isEmpty()) outTimer = ctx.executor().schedule(() -> releaseOut(ctx), out.peek().due - now, TimeUnit.NANOSECONDS);
	}

	@Override
	public void handlerRemoved(ChannelHandlerContext ctx) {
		if (inTimer != null) inTimer.cancel(false);
		if (outTimer != null) outTimer.cancel(false);
		for (Held h : in) io.netty.util.ReferenceCountUtil.release(h.msg);
		for (Held h : out) io.netty.util.ReferenceCountUtil.release(h.msg);
		in.clear();
		out.clear();
	}
}
