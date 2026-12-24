package com.mmujtabamain.lmpmc.lmp;

/** Monotonic microsecond clock for LMP core calls. */
public final class LmpTime
{
    private static long last;

    private LmpTime() { }

    /** Monotonic microsecond timestamp, never moving backwards within this process. */
    public static synchronized long monotonicMicros()
    {
        long now = System.nanoTime() / 1_000L;
        if (now < last) now = last;
        last = now;
        return now;
    }
}
