package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;

/** One immutable player-info ADD_PLAYER entry copied as primitive/string values. */
public record PlayerInfoEntry(String profileId, String name)
{
    public PlayerInfoEntry
    {
        Objects.requireNonNull(profileId, "profileId");
        Objects.requireNonNull(name, "name");
    }
}
