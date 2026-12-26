package com.mmujtabamain.lmpmc.preview;

/** Owner-thread clock boundary used for local preview expiry. */
@FunctionalInterface
public interface PreviewClock
{
    PreviewClock SYSTEM = System::currentTimeMillis;

    long nowMillis();
}
