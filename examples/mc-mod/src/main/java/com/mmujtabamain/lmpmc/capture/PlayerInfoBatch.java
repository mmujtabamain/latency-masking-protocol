package com.mmujtabamain.lmpmc.capture;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Immutable bounded batch of player-info entries with no retained profile objects. */
public final class PlayerInfoBatch
{
    public static final PlayerInfoBatch EMPTY = new PlayerInfoBatch(new PlayerInfoEntry[0]);

    private final PlayerInfoEntry[] entries;

    public PlayerInfoBatch(PlayerInfoEntry[] source)
    {
        Objects.requireNonNull(source, "source");
        entries = source.clone();
        for (PlayerInfoEntry entry : entries) Objects.requireNonNull(entry, "entry");
    }

    public int size()
    {
        return entries.length;
    }

    public boolean isEmpty()
    {
        return entries.length == 0;
    }

    public PlayerInfoEntry get(int index)
    {
        return entries[index];
    }

    public List<PlayerInfoEntry> entries()
    {
        return List.of(entries);
    }

    @Override
    public boolean equals(Object other)
    {
        return this == other
               || (other instanceof PlayerInfoBatch batch && Arrays.equals(entries, batch.entries));
    }

    @Override
    public int hashCode()
    {
        return Arrays.hashCode(entries);
    }

    @Override
    public String toString()
    {
        return "PlayerInfoBatch[count=" + entries.length + "]";
    }
}
