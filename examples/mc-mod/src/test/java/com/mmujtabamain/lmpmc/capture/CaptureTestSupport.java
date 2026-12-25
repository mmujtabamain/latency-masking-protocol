package com.mmujtabamain.lmpmc.capture;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

final class CaptureTestSupport
{
    private CaptureTestSupport() { }

    static PacketSnapshot generic(ConnectionTap tap, WireFlow flow)
    {
        return new PacketSnapshot.Generic(tap.connectionId(), tap.nextSequence(), flow, "test:packet");
    }

    static PacketSnapshot generic(ConnectionTap tap, long sequence)
    {
        return new PacketSnapshot.Generic(tap.connectionId(), sequence, WireFlow.SERVERBOUND, "test:packet");
    }

    static void await(BooleanSupplier condition, String description)
    {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean())
        {
            if (System.nanoTime() > deadline)
                throw new AssertionError("timed out waiting for " + description);
            try
            {
                Thread.sleep(5);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted waiting for " + description, e);
            }
        }
    }

    static <T> List<T> copy(java.util.Collection<T> source)
    {
        synchronized (source)
        {
            return new ArrayList<>(source);
        }
    }

    static Throwable runOffThread(ThrowingRunnable action)
    {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(
                () -> {
                    try
                    {
                        action.run();
                    }
                    catch (Throwable t)
                    {
                        failure.set(t);
                    }
                }, "capture-test-off-thread"
        );
        thread.start();
        try
        {
            thread.join(5_000);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        return failure.get();
    }

    @FunctionalInterface
    interface ThrowingRunnable
    {
        void run() throws Exception;
    }
}
