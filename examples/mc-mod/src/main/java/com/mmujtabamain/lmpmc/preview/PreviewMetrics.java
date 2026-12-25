package com.mmujtabamain.lmpmc.preview;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Owner-thread counters for accepted, replaced, restored, dropped and failed preview work. */
public final class PreviewMetrics
{
    public enum Counter
    {
        APPLIED,
        APPLIED_MOVEMENT,
        APPLIED_BLOCK,
        APPLIED_STATUS,
        DROPPED_QUEUE_BOUNDS,
        AUTHORITATIVE_REPLACEMENTS,
        AUTHORITATIVE_MOVEMENT,
        AUTHORITATIVE_BLOCK,
        AUTHORITATIVE_STATUS,
        AUTHORITATIVE_CONFIRMED,
        REJECTED,
        STALE_AUTHORITATIVE_SKIPPED,
        RESTORED,
        RESTORED_MOVEMENT,
        RESTORED_BLOCK,
        RESTORED_STATUS,
        RESTORED_BY_REJECTION,
        RESTORED_BY_EXPIRY,
        RESTORED_BY_REVOKE,
        RESTORED_BY_RESET,
        DROPPED_INVALID,
        DROPPED_INVALID_STATE,
        DROPPED_INVALID_STACK,
        DROPPED_WRONG_LEVEL,
        DROPPED_LOCAL_PLAYER,
        DROPPED_NO_TARGET,
        DROPPED_UNLOADED_CHUNK,
        DROPPED_BLOCK_ENTITY,
        DROPPED_DUPLICATE,
        DROPPED_COVERED,
        DROPPED_EXPIRED,
        DROPPED_BARRIER,
        DROPPED_REVOKED,
        DROPPED_PLAYER_BOUNDS,
        DROPPED_BLOCK_BOUNDS,
        DROPPED_STREAM_BOUNDS,
        FAILURES
    }

    private final EnumMap<Counter, Long> counts = new EnumMap<>(Counter.class);

    void increment(Counter counter)
    {
        counts.merge(counter, 1L, Long::sum);
    }

    public long get(Counter counter)
    {
        return counts.getOrDefault(counter, 0L);
    }

    public long totalDropped()
    {
        long total = 0;
        for (Map.Entry<Counter, Long> entry : counts.entrySet())
        {
            if (entry.getKey().name().startsWith("DROPPED_"))
            {
                total += entry.getValue();
            }
        }
        return total;
    }

    public Map<Counter, Long> snapshot()
    {
        return Collections.unmodifiableMap(new EnumMap<>(counts));
    }

    public void reset()
    {
        counts.clear();
    }
}
