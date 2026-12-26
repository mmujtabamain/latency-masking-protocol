package com.mmujtabamain.lmpmc.capture;

/** One block position/state pair copied out of a clientbound update packet. */
public record BlockUpdate(long blockPos, int blockStateId)
{
}
