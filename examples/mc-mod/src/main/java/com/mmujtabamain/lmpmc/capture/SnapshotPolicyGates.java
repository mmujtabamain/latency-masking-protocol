package com.mmujtabamain.lmpmc.capture;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Objects;

/**
 * Explicit owner-thread capture policy gates: a bounded recent-key duplicate filter and a
 * primitive sanity validator. The packet tap never touches these gates; the owner-thread pump
 * evaluates them before the LMP/preview sink.
 */
public final class SnapshotPolicyGates implements DuplicateGate, PreHandleGate
{
    public static final int DEFAULT_RECENT_KEYS = 1024;

    private record Key(long connectionId, long sequence, int flow)
    {
    }

    private final int capacity;
    private final ArrayDeque<Key> recent = new ArrayDeque<>();
    private final HashSet<Key> recentSet = new HashSet<>();

    public SnapshotPolicyGates()
    {
        this(DEFAULT_RECENT_KEYS);
    }

    public SnapshotPolicyGates(int capacity)
    {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        this.capacity = capacity;
    }

    @Override
    public boolean isDuplicate(PacketSnapshot snapshot)
    {
        Objects.requireNonNull(snapshot, "snapshot");
        Key key = new Key(snapshot.connectionId(), snapshot.sequence(), snapshot.flow().ordinal());
        if (recentSet.contains(key)) return true;
        if (recent.size() >= capacity)
        {
            Key oldest = recent.pollFirst();
            if (oldest != null) recentSet.remove(oldest);
        }
        recent.addLast(key);
        recentSet.add(key);
        return false;
    }

    @Override
    public void preHandle(PacketSnapshot snapshot)
    {
        if (snapshot == null) throw new IllegalArgumentException("null snapshot");
        if (snapshot.connectionId() < 0) throw new IllegalArgumentException("negative connection id");
        if (snapshot.sequence() < 0) throw new IllegalArgumentException("negative sequence");
        if (snapshot.flow() == null) throw new IllegalArgumentException("missing flow");
        if (snapshot.packetTypeId() == null) throw new IllegalArgumentException("missing packet type");
        if (snapshot.playerIdentity() == null) throw new IllegalArgumentException("missing identity");
    }

    public int recentKeyCount()
    {
        return recent.size();
    }
}
