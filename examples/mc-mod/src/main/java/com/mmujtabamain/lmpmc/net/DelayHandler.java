package com.mmujtabamain.lmpmc.net;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;

import java.util.ArrayDeque;
import java.util.function.IntSupplier;

/**
 * Simulated transport latency: holds every inbound or outbound message of a Netty channel for the live delay of that
 * direction. Each direction is one FIFO queue with monotonic due times, so a message never overtakes the one ahead of
 * it even when the live delay shrinks to zero. There is no jitter. The handler is Minecraft-free and releases held
 * buffers when removed.
 */
public final class DelayHandler extends ChannelDuplexHandler
{
    public static final String NAME = "lmp_mc_delay";

    /** Delay of one direction in milliseconds; a null direction is not delayed. */
    public record Direction(IntSupplier delayMs)
    {
        int draw()
        {
            if (delayMs == null) return 0;
            try
            {
                return Math.max(0, delayMs.getAsInt());
            }
            catch (Throwable failure)
            {
                return 0;
            }
        }
    }

    private record Held(long due, Object msg, ChannelPromise promise)
    {
    }

    private final Direction inbound;
    private final Direction outbound;
    private final ArrayDeque<Held> in = new ArrayDeque<>();
    private final ArrayDeque<Held> out = new ArrayDeque<>();
    private ScheduledFuture<?> inTimer;
    private ScheduledFuture<?> outTimer;
    private boolean removed;

    public DelayHandler(Direction inbound, Direction outbound)
    {
        this.inbound = inbound;
        this.outbound = outbound;
    }

    /** Due time in nanoseconds: now + delay, never before the previous message's (FIFO). */
    public static long due(long now, int delayMs, long lastDue)
    {
        long delayNanos = (long) Math.max(0, delayMs) * 1_000_000L;
        return Math.max(now + delayNanos, lastDue);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg)
    {
        if (removed)
        {
            ReferenceCountUtil.release(msg);
            return;
        }
        int delay = inbound == null ? 0 : inbound.draw();
        if (delay == 0 && in.isEmpty())
        {
            ctx.fireChannelRead(msg);
            return;
        }
        long now = System.nanoTime();
        long lastDue = in.isEmpty() ? 0L : in.peekLast().due;
        in.add(new Held(due(now, delay, lastDue), msg, null));
        if (inTimer == null) releaseIn(ctx);
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise)
    {
        if (removed)
        {
            ReferenceCountUtil.release(msg);
            if (promise != null)
            {
                try
                {
                    promise.tryFailure(new IllegalStateException("handler removed"));
                }
                catch (Throwable ignored)
                {
                    // Best-effort cleanup only.
                }
            }
            return;
        }
        int delay = outbound == null ? 0 : outbound.draw();
        if (delay == 0 && out.isEmpty())
        {
            ctx.write(msg, promise);
            return;
        }
        long now = System.nanoTime();
        long lastDue = out.isEmpty() ? 0L : out.peekLast().due;
        out.add(new Held(due(now, delay, lastDue), msg, promise));
        if (outTimer == null) releaseOut(ctx);
    }

    private void releaseIn(ChannelHandlerContext ctx)
    {
        inTimer = null;
        if (removed) return;
        long now = System.nanoTime();
        boolean any = false;
        while (!in.isEmpty() && in.peek().due <= now)
        {
            ctx.fireChannelRead(in.poll().msg);
            any = true;
        }
        if (any) ctx.fireChannelReadComplete();
        if (!in.isEmpty() && !removed)
        {
            inTimer = ctx.executor().schedule(
                    () -> releaseIn(ctx),
                    Math.max(0L, in.peek().due - now), java.util.concurrent.TimeUnit.NANOSECONDS
            );
        }
    }

    private void releaseOut(ChannelHandlerContext ctx)
    {
        outTimer = null;
        if (removed) return;
        long now = System.nanoTime();
        boolean any = false;
        while (!out.isEmpty() && out.peek().due <= now)
        {
            Held held = out.poll();
            ctx.write(held.msg, held.promise);
            any = true;
        }
        if (any) ctx.flush();
        if (!out.isEmpty() && !removed)
        {
            outTimer = ctx.executor().schedule(
                    () -> releaseOut(ctx),
                    Math.max(0L, out.peek().due - now), java.util.concurrent.TimeUnit.NANOSECONDS
            );
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx)
    {
        removed = true;
        if (inTimer != null)
        {
            inTimer.cancel(false);
            inTimer = null;
        }
        if (outTimer != null)
        {
            outTimer.cancel(false);
            outTimer = null;
        }
        releaseQueue(in);
        releaseQueue(out);
    }

    private static void releaseQueue(ArrayDeque<Held> queue)
    {
        Held held;
        while ((held = queue.poll()) != null)
        {
            try
            {
                ReferenceCountUtil.release(held.msg);
            }
            catch (Throwable ignored)
            {
                // Best-effort cleanup only.
            }
        }
    }

    /** Pending held messages in both directions (for diagnostics/tests). */
    public int pendingInbound()
    {
        return in.size();
    }

    public int pendingOutbound()
    {
        return out.size();
    }
}
