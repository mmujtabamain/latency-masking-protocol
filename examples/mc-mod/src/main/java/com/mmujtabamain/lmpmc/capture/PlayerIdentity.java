package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;

/**
 * Immutable copy of the player identity bound to a server connection at join time. The hook thread can read this
 * without touching mutable server state.
 */
public record PlayerIdentity(long entityId, String uuid)
{
    public static final PlayerIdentity NONE = new PlayerIdentity(0L, "");

    public PlayerIdentity
    {
        Objects.requireNonNull(uuid, "uuid");
    }

    public boolean isBound()
    {
        return !uuid.isEmpty();
    }
}
