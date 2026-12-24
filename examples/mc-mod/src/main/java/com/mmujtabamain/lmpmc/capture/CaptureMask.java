package com.mmujtabamain.lmpmc.capture;

/** Bit mask of connection directions a {@link ConnectionTap} observes. */
public final class CaptureMask
{
    public static final int NONE = 0;
    public static final int INBOUND = 1;
    public static final int OUTBOUND = 1 << 1;
    public static final int BOTH = INBOUND | OUTBOUND;

    private CaptureMask() { }
}
