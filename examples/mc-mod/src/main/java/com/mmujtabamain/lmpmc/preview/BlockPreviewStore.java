package com.mmujtabamain.lmpmc.preview;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;

/**
 * Bounded per-block-pos preview overlay with the confirmed state captured before the first preview and refreshed on
 * authoritative updates.
 */
public final class BlockPreviewStore
{
    public static final int MAX_BLOCK_ENTRIES = 256;

    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>();

    public int size()
    {
        return entries.size();
    }

    public boolean hasEntry(long blockPos)
    {
        return entries.containsKey(blockPos);
    }

    public boolean hasActivePreview(long blockPos)
    {
        Entry entry = entries.get(blockPos);
        return entry != null && entry.active != null;
    }

    public int activeStateId(long blockPos)
    {
        Entry entry = entries.get(blockPos);
        return entry == null || entry.active == null ? -1 : entry.active.value();
    }

    Entry entry(long blockPos)
    {
        return entries.get(blockPos);
    }

    Entry getOrCreate(long blockPos)
    {
        Entry existing = entries.get(blockPos);
        if (existing != null)
        {
            return existing;
        }
        if (entries.size() >= MAX_BLOCK_ENTRIES)
        {
            return null;
        }
        Entry created = new Entry(blockPos);
        entries.put(blockPos, created);
        return created;
    }

    Collection<Entry> entries()
    {
        return new ArrayList<>(entries.values());
    }

    void remove(long blockPos)
    {
        entries.remove(blockPos);
    }

    void removeIfCleared(long blockPos)
    {
        Entry entry = entries.get(blockPos);
        if (entry != null && entry.active == null)
        {
            entries.remove(blockPos);
        }
    }

    void clear()
    {
        entries.clear();
    }

    void prune()
    {
        entries.values().removeIf(entry -> entry.active == null);
    }

    static final class Entry extends RemotePreviewOverlay.Slot<Integer>
    {
        final long blockPos;

        Entry(long blockPos)
        {
            this.blockPos = blockPos;
        }
    }
}
