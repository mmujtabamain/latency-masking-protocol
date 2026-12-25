package com.mmujtabamain.lmpmc.natives;

/** Java mirror of {@code struct lmp_config} (13 fields, durations in microseconds). */
public record LmpConfig(int outgoingCap, int incomingCap, int physicalCap, int probeBudget,
                        long enterSaving, long probeTimeout, long probeSpacing, long staleMeasurement, long lease,
                        long leaseRenew, long idleDemote, long expiry, long operationExpiry)
{
    public static final long SECOND = 1_000_000L;
    public static final long MILLIS = 1_000L;

    public static final LmpConfig DEFAULT = new LmpConfig(
            4, 4, 8, 2, 10 * MILLIS,
            3 * SECOND, 100 * MILLIS, 30 * SECOND, 30 * SECOND, 10 * SECOND, 30 * SECOND,
            5 * SECOND, 5 * SECOND
    );

    public LmpConfig
    {
        if (outgoingCap < 0 || outgoingCap > 255 || incomingCap < 0 || incomingCap > 255
            || physicalCap < 0 || physicalCap > 255 || probeBudget < 0 || probeBudget > 255)
        {
            throw new IllegalArgumentException("LMP caps must be 0..255");
        }
        if (enterSaving < 0 || probeTimeout < 0 || probeSpacing < 0 || staleMeasurement < 0
            || lease <= 0 || leaseRenew <= 0 || leaseRenew >= lease || idleDemote < 0
            || expiry <= 0 || operationExpiry <= 0)
        {
            throw new IllegalArgumentException("invalid LMP timing configuration");
        }
    }

    public static LmpConfig defaults()
    {
        return DEFAULT;
    }

    public long[] toNative()
    {
        return new long[]{
                outgoingCap, incomingCap, physicalCap, probeBudget, enterSaving,
                probeTimeout, probeSpacing, staleMeasurement, lease, leaseRenew, idleDemote, expiry,
                operationExpiry
        };
    }
}
