package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;

/**
 * Bounded per-remote-player overlay state plus per-(publisher, stream) sequence/coverage memory.
 *
 * <p>Only primitives and immutable decoded values are stored. Overflow drops the newest preview;
 * existing entries and their confirmed state are never evicted to make room.
 */
public final class RemotePreviewOverlay
{
    public static final int MAX_PLAYER_ENTRIES = 64;
    public static final int MAX_STREAM_ENTRIES = 64;

    private final LinkedHashMap<Integer, PlayerEntry> players = new LinkedHashMap<>();
    private final LinkedHashMap<StreamKey, StreamState> streams = new LinkedHashMap<>();

    public int playerCount()
    {
        return players.size();
    }

    public int streamCount()
    {
        return streams.size();
    }

    public boolean hasPlayer(int entityId)
    {
        return players.containsKey(entityId);
    }

    public boolean hasActiveMovement(int entityId)
    {
        PlayerEntry entry = players.get(entityId);
        return entry != null && entry.movement.active != null;
    }

    public boolean hasActiveStatus(int entityId)
    {
        PlayerEntry entry = players.get(entityId);
        return entry != null && (entry.livingFlags.active != null
                                 || entry.mainHand.active != null || entry.offHand.active != null);
    }

    public long activeMovementSequence(int entityId)
    {
        PlayerEntry entry = players.get(entityId);
        return entry == null || entry.movement.active == null
               ? -1L : entry.movement.active.sequence;
    }

    PlayerEntry player(int entityId)
    {
        return players.get(entityId);
    }

    PlayerEntry getOrCreatePlayer(int entityId)
    {
        PlayerEntry existing = players.get(entityId);
        if (existing != null)
        {
            return existing;
        }
        if (players.size() >= MAX_PLAYER_ENTRIES)
        {
            return null;
        }
        PlayerEntry created = new PlayerEntry(entityId);
        players.put(entityId, created);
        return created;
    }

    void removePlayer(int entityId)
    {
        players.remove(entityId);
    }

    Collection<PlayerEntry> players()
    {
        return new ArrayList<>(players.values());
    }

    void clearPlayers()
    {
        players.clear();
    }

    StreamState stream(int publisherId, int stream)
    {
        return streams.get(new StreamKey(publisherId, stream));
    }

    StreamState getOrCreateStream(int publisherId, int stream)
    {
        StreamKey key = new StreamKey(publisherId, stream);
        StreamState existing = streams.get(key);
        if (existing != null)
        {
            return existing;
        }
        if (streams.size() >= MAX_STREAM_ENTRIES)
        {
            return null;
        }
        StreamState created = new StreamState();
        streams.put(key, created);
        return created;
    }

    void clear()
    {
        players.clear();
        streams.clear();
    }

    static final class PlayerEntry
    {
        final int entityId;
        final Slot<MovementState> movement = new Slot<>();
        final ArrayDeque<MovementRecord> movementHistory = new ArrayDeque<>();
        final Slot<Integer> livingFlags = new Slot<>();
        final Slot<EncodedStack> mainHand = new Slot<>();
        final Slot<EncodedStack> offHand = new Slot<>();

        PlayerEntry(int entityId)
        {
            this.entityId = entityId;
        }

        Slot<EncodedStack> handSlot(PreviewElements.Hand hand)
        {
            return hand == PreviewElements.Hand.MAIN_HAND ? mainHand : offHand;
        }

        void recordMovement(long sequence, MovementState state)
        {
            movementHistory.addLast(new MovementRecord(sequence, state));
            while (movementHistory.size() > MAX_MOVEMENT_HISTORY) movementHistory.removeFirst();
        }
    }

    static final int MAX_MOVEMENT_HISTORY = 256;

    record MovementRecord(long sequence, MovementState state)
    {
    }

    static final class Slot<T>
    {
        T confirmed;
        boolean hasConfirmed;
        Active<T> active;
        Pending<T> pending;
        Barrier barrier;

        void clearAll()
        {
            confirmed = null;
            hasConfirmed = false;
            active = null;
            pending = null;
            barrier = null;
        }

        void clearConfirmedCacheIfNoOverlay()
        {
            if (active == null && pending == null && barrier == null)
            {
                confirmed = null;
                hasConfirmed = false;
            }
        }
    }

    static final class Active<T>
    {
        final long sequence;
        final int publisherId;
        final T value;
        final long appliedAtMillis;

        Active(long sequence, int publisherId, T value, long appliedAtMillis)
        {
            this.sequence = sequence;
            this.publisherId = publisherId;
            this.value = value;
            this.appliedAtMillis = appliedAtMillis;
        }
    }

    static final class Pending<T>
    {
        final long sequence;
        final int publisherId;
        final T value;
        final long queuedAtMillis;

        Pending(long sequence, int publisherId, T value, long queuedAtMillis)
        {
            this.sequence = sequence;
            this.publisherId = publisherId;
            this.value = value;
            this.queuedAtMillis = queuedAtMillis;
        }
    }

    static final class Barrier
    {
        final int stream;
        Integer publisherId;
        long startedAtMillis;

        Barrier(int stream, Integer publisherId, long startedAtMillis)
        {
            this.stream = stream;
            this.publisherId = publisherId;
            this.startedAtMillis = startedAtMillis;
        }

        boolean matches(int expectedStream, int publisherId)
        {
            return stream == expectedStream
                   && (this.publisherId == null || this.publisherId == publisherId);
        }
    }

    static final class StreamState
    {
        boolean hasLastSeen;
        long lastSeen;
        boolean hasCoverage;
        long coverage;

        boolean isCovered(long sequence)
        {
            return hasCoverage && sequence <= coverage;
        }

        boolean isDuplicateOrLate(long sequence)
        {
            return hasLastSeen && sequence <= lastSeen;
        }

        void recordSeen(long sequence)
        {
            if (!hasLastSeen || sequence > lastSeen)
            {
                lastSeen = sequence;
            }
            hasLastSeen = true;
        }

        void recordCoverage(long sequence)
        {
            if (!hasCoverage || sequence > coverage)
            {
                coverage = sequence;
            }
            hasCoverage = true;
        }
    }

    private static final class StreamKey
    {
        final int publisherId;
        final int stream;

        StreamKey(int publisherId, int stream)
        {
            this.publisherId = publisherId;
            this.stream = stream;
        }

        @Override
        public boolean equals(Object other)
        {
            return other instanceof StreamKey key
                   && key.publisherId == publisherId && key.stream == stream;
        }

        @Override
        public int hashCode()
        {
            return 31 * publisherId + stream;
        }
    }
}
