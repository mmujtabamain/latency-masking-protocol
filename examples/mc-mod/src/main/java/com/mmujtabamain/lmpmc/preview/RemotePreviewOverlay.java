package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;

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
               ? -1L : entry.movement.active.id().sequence();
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
        final Slot<Boolean> sneaking = new Slot<>();
        final Slot<com.mmujtabamain.lmpmc.capture.CaptureObservation.Action> swing = new Slot<>();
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
    }

    static class Slot<T>
    {
        T confirmed;
        boolean hasConfirmed;
        PacketReconciler.Change<T> active;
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

    private record StreamKey(int publisherId, int stream) { }
}
